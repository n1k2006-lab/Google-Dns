package com.example.googleautotunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import io.nekohasekai.libbox.PlatformInterface
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Мост между Android `VpnService` и ядром `libbox`:
 *  - реализует `PlatformInterface` (`protect(fd)`, `openTun`, UID/пакеты, логи);
 *  - отслеживает физические сети одним `NetworkCallback` с приоритетом
 *    `VALIDATED → Ethernet → Wi-Fi → остальные` и передаёт лучший интерфейс в `libbox`;
 *  - владеет `tunInterface` под общим [resourceLock] сервиса, чтобы `stopTunnel()`
 *    никогда не терял дескриптор TUN.
 *
 * Логика вынесена из `TunnelVpnService`, потому что сам сервис на JVM не протестируешь
 * (Android API + libbox): приоритет сетей — чистая функция и покрыт unit-тестами
 * ([LibboxPlatformAdapterTest]).
 */
class LibboxPlatformAdapter(
    private val vpnService: VpnService,
    private val resourceLock: Any,
    private val createTunBuilder: () -> VpnService.Builder,
    private val isRunning: () -> Boolean,
    private val isAdBlockDnsEnabled: () -> Boolean,
    private val isExcludeSplitMode: () -> Boolean,
    private val onActiveNetworkChanged: (previousId: String, newId: String) -> Unit,
    /**
     * Активен ли режим «Только Smart DNS». Тогда DNS VPN-интерфейса — виртуальный
     * адрес [SmartDnsConfigBuilder.TUN_DNS_ADDRESS] (`172.19.0.2`), а не `1.1.1.1`:
     * пакеты на него уходят в TUN, где правило `protocol: dns -> dns-out` отдаёт их
     * выбранному Smart DNS. Адрес Cloudflare брать нельзя — Android в режиме
     * «Частный DNS: Авто» видит у него DoT и уводит запросы на `1.1.1.1:853` мимо
     * Smart DNS; входящий DoT на порт 853 из `tun-in` блокируется в самом конфиге.
     * AdGuard здесь тоже не годится: его ответы шли бы мимо Smart DNS.
     */
    private val isSmartDnsMode: () -> Boolean = { false }
) {

    companion object {
        private const val TAG = "LibboxPlatformAdapter"

        /**
         * MTU TUN-интерфейса. 1500 совпадает с MTU обычного Ethernet/Wi-Fi: при 1280
         * крупные пакеты фрагментировались, и скорость заметно проседала. Значение
         * обязано совпадать с `mtu` у `tun-in` в конфигах sing-box
         * ([SubscriptionParser] и [SmartDnsConfigBuilder]).
         */
        const val TUN_MTU = 1500

        /**
         * Приоритет физической сети для `updateDefaultInterface` (чем больше — тем лучше):
         * проверенный выход в интернет важнее непроверенного, провод/Wi-Fi важнее мобильной
         * сети. Без этого при одновременном Wi-Fi и 4G libbox мог получить мобильный
         * интерфейс. Чистая функция — покрыта JVM-тестами.
         */
        fun networkPriority(
            validated: Boolean,
            ethernet: Boolean,
            wifi: Boolean
        ): Int {
            var score = 0
            if (validated) score += 100
            when {
                ethernet -> score += 20
                wifi -> score += 10
            }
            return score
        }

        /**
         * Аргументы `updateDefaultInterface` под конкретную сборку libbox.
         *
         * В sing-box v1.10.x сигнатура была `(interfaceName, interfaceIndex)`, в v1.11.x
         * в `experimental/libbox/platform.go` добавились `isExpensive` и `isConstrained`
         * (`UpdateDefaultInterface(interfaceName string, interfaceIndex int32, isExpensive
         * bool, isConstrained bool)`). Поэтому метод вызывается рефлексией по реальному
         * числу параметров, а 4-аргументная форма имеет приоритет.
         *
         * @param metered сеть тарифицируется; `null` (возможности сети неизвестны) —
         *   считаем нелимитной, то есть `isExpensive = false`
         * @return готовый список аргументов или `null`, если такая сигнатура не поддержана
         */
        fun defaultInterfaceArguments(
            parameterCount: Int,
            interfaceName: String,
            interfaceIndex: Int,
            metered: Boolean?
        ): List<Any>? = when (parameterCount) {
            // v1.11.x: isExpensive = сеть лимитная, isConstrained нам неизвестен.
            4 -> listOf(interfaceName, interfaceIndex, metered ?: false, false)
            // v1.10.x: прежняя пара аргументов.
            2 -> listOf(interfaceName, interfaceIndex)
            else -> null
        }
    }

    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null

    @Volatile
    private var platformInterfaceListener: Any? = null

    /**
     * Кэш метода `updateDefaultInterface`: рефлексия на каждый колбэк сети — лишняя
     * работа в горячем пути смены Wi-Fi ↔ 4G. Метод ищется по имени, потому что
     * сигнатура зависит от сборки libbox (v1.10 — 2 аргумента, v1.11 — 4).
     */
    @Volatile
    private var cachedUpdateInterfaceMethod: Method? = null

    private var networkCallbackRegistered = false

    @Volatile
    private var lastNetworkId: String? = null

    /**
     * Живые физические сети (не VPN). Один колбэк вместо двух прежних: раньше
     * `networkCallback` и `platformInterfaceCallback` дублировали друг друга, а
     * `cm.allNetworks` (deprecated) мог отдать мобильную сеть поверх Wi-Fi.
     */
    private val physicalNetworks = ConcurrentHashMap<Network, NetworkCapabilities>()

    /**
     * Единый колбэк физических сетей: и default interface для libbox, и сброс зависших
     * соединений при смене Wi-Fi ↔ 4G.
     */
    private val physicalNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkCapabilitiesOf(network)?.let { physicalNetworks[network] = it }
            handlePhysicalNetworkChange()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            physicalNetworks[network] = networkCapabilities
            handlePhysicalNetworkChange()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            // Адрес на том же интерфейсе мог смениться (новый DHCP/NAT): libbox должен
            // получить актуальный индекс, даже если «лучшая сеть» формально та же.
            if (network == bestPhysicalNetwork()) notifyDefaultInterface(network)
        }

        override fun onLost(network: Network) {
            physicalNetworks.remove(network)
            // Сеть пропала: передаём libbox оставшуюся и рвём соединения, висевшие на старой.
            handlePhysicalNetworkChange(forceReset = true)
        }
    }

    fun hasTun(): Boolean = synchronized(resourceLock) { tunInterface != null }

    /** Вызывать строго под `synchronized(resourceLock)` при остановке туннеля. */
    fun detachTunLocked(): ParcelFileDescriptor? {
        val current = tunInterface
        tunInterface = null
        return current
    }

    fun registerNetworkMonitor() {
        if (networkCallbackRegistered) return
        try {
            val cm = vpnService.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm?.registerNetworkCallback(req, physicalNetworkCallback)
            // `onAvailable` приходит асинхронно, а `startDefaultInterfaceMonitor()` уже
            // при старте libbox спрашивает сеть: без записи sing-box поднялся бы без
            // default interface и первые секунды не видел интернет.
            primePhysicalNetwork(cm)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            AppLog.w(TAG, "Не удалось подписаться на физические сети", e)
        }
    }

    /**
     * Кладёт активную сеть в [physicalNetworks] сразу после подписки на колбэк.
     * Проверяем те же возможности, что и в [NetworkRequest]: интернет и «не VPN».
     */
    private fun primePhysicalNetwork(cm: ConnectivityManager?) {
        if (cm == null) return
        try {
            val active = cm.activeNetwork ?: return
            val capabilities = cm.getNetworkCapabilities(active) ?: return
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return
            physicalNetworks[active] = capabilities
        } catch (e: Exception) {
            AppLog.w(TAG, "Не удалось прочитать активную физическую сеть", e)
        }
    }

    fun unregisterNetworkMonitor() {
        if (networkCallbackRegistered) {
            try {
                val cm = vpnService.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as? ConnectivityManager
                cm?.unregisterNetworkCallback(physicalNetworkCallback)
            } catch (_: Exception) {
            }
            networkCallbackRegistered = false
        }
        physicalNetworks.clear()
        lastNetworkId = null
    }

    fun stopDefaultInterfaceMonitor() {
        platformInterfaceListener = null
        cachedUpdateInterfaceMethod = null
    }

    /**
     * Есть ли активная физическая сеть с выходом в интернет (не сам VPN).
     *
     * При смене Wi-Fi ↔ 4G IP-адрес пропадает на секунды, пинг через туннель падает,
     * и раньше это выглядело как «сервер умер». Если колбэк только зарегистрировался
     * и `VALIDATED` ещё не пришёл, считаем сеть живой: лучше пропустить одно
     * переключение, чем счесть туннель мёртвым.
     */
    fun hasPhysicalInternet(): Boolean {
        val networks = physicalNetworks.values
        if (networks.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }) {
            return true
        }
        return networks.isNotEmpty()
    }

    /** Пакеты из настроек, которые реально установлены на устройстве. */
    fun resolveAllowedPackages(): List<String> {
        val pm = vpnService.packageManager
        val result = mutableListOf<String>()
        for (pkg in Prefs.getTargetPackages(vpnService)) {
            val installed = try {
                pm.getApplicationInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
            if (installed) {
                result.add(pkg)
            } else {
                AppLog.w(TAG, "Пакет не найден: $pkg")
            }
        }
        return result
    }

    fun createPlatformProxy(): PlatformInterface {
        return Proxy.newProxyInstance(
            PlatformInterface::class.java.classLoader,
            arrayOf(PlatformInterface::class.java)
        ) { _, method, args ->
            when (method.name) {
                "autoDetectInterfaceControl" -> {
                    val fd = (args?.getOrNull(0) as? Number)?.toInt() ?: -1
                    if (fd >= 0) vpnService.protect(fd)
                    null
                }
                "openTun" -> openTunInterface()
                "usePlatformAutoDetectInterfaceControl" -> true
                "usePlatformDefaultInterfaceMonitor" -> true
                "useProcFS" -> false
                "underNetworkExtension" -> false
                "includeAllNetworks" -> false
                "startDefaultInterfaceMonitor" -> {
                    startDefaultInterfaceMonitor(args?.getOrNull(0))
                    null
                }
                "closeDefaultInterfaceMonitor" -> {
                    stopDefaultInterfaceMonitor()
                    null
                }
                // Ниже методы с примитивными возвратами: вернуть из прокси null нельзя,
                // это даст NPE внутри JNI-вызова libbox.
                "findConnectionOwner" -> -1
                // Пустая строка, а не null: gomobile-мост ждёт непустую строку, а
                // sing-box просто не сопоставит правило `package_name`.
                "packageNameByUid" ->
                    packageNameForUid((args?.getOrNull(0) as? Number)?.toInt() ?: -1) ?: ""
                "uidByPackageName" -> uidForPackage(args?.getOrNull(0) as? String)
                "writeLog" -> {
                    AppLog.i(TunnelVpnService.TAG, "libbox: ${args?.getOrNull(0) ?: ""}")
                    null
                }
                // Объектные возвраты: null здесь безопасен. В v1.11.x `Interfaces()`
                // разбирает nil-итератор (`iteratorToArray` возвращает nil), а
                // `ReadWIFIState` явно проверяет nil; default interface приходит
                // отдельным колбэком updateDefaultInterface.
                "getInterfaces", "readWIFIState", "sendNotification" -> null
                // Прочие методы (в том числе новые в свежих сборках libbox): безопасный
                // дефолт строго по типу возврата — null допустим только для объектов.
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Short::class.javaPrimitiveType -> 0.toShort()
                    Byte::class.javaPrimitiveType -> 0.toByte()
                    Char::class.javaPrimitiveType -> '\u0000'
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    // Строка не может быть null: JNI-мост libbox её разыменовывает.
                    String::class.java -> ""
                    else -> null
                }
            }
        } as PlatformInterface
    }

    /**
     * libbox ждёт от платформы актуальный default interface при
     * usePlatformDefaultInterfaceMonitor = true. Без этих колбэков монитор
     * остаётся с индексом -1, и sing-box не видит смену сети.
     */
    private fun startDefaultInterfaceMonitor(listener: Any?) {
        if (listener == null) return
        platformInterfaceListener = listener
        // Метод ищем один раз: рефлексия на каждый колбэк сети — лишняя работа.
        cachedUpdateInterfaceMethod = findUpdateInterfaceMethod(listener)
        if (cachedUpdateInterfaceMethod == null) {
            // Молчать нельзя: при смене API в libbox sing-box перестал бы видеть сеть.
            AppLog.w(TAG, "Метод updateDefaultInterface(...) не найден в libbox")
        } else {
            AppLog.i(
                TAG,
                "Монитор сетей libbox: updateDefaultInterface с " +
                    "${cachedUpdateInterfaceMethod?.parameterTypes?.size} аргументами"
            )
        }
        // Сразу отдаём текущую лучшую сеть: libbox не должен ждать следующего колбэка.
        bestPhysicalNetwork()?.let { notifyDefaultInterface(it) }
    }

    /**
     * `updateDefaultInterface` из сгенерированного gomobile интерфейса
     * `InterfaceUpdateListener`: 4 аргумента в v1.11.x, 2 — в v1.10.x.
     * Предпочитаем 4-аргументную форму, чтобы `isExpensive`/`isConstrained` доходили
     * до ядра, но на старой сборке AAR корректно работаем и с прежней парой.
     */
    private fun findUpdateInterfaceMethod(listener: Any): Method? =
        listener.javaClass.methods
            .filter { it.name == "updateDefaultInterface" }
            .sortedByDescending { it.parameterTypes.size }
            .firstOrNull { it.parameterTypes.size == 4 || it.parameterTypes.size == 2 }

    /**
     * Лучшая физическая сеть: VALIDATED важнее транспорта, Ethernet/Wi-Fi важнее мобильной.
     * Без этого при одновременном Wi-Fi и 4G libbox мог получить мобильный интерфейс.
     */
    private fun bestPhysicalNetwork(): Network? =
        physicalNetworks.entries
            .maxByOrNull { (_, caps) ->
                val validated = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                networkPriority(
                    validated = validated,
                    ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                    wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                )
            }
            ?.key

    private fun networkCapabilitiesOf(network: Network): NetworkCapabilities? = try {
        (vpnService.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?.getNetworkCapabilities(network)
    } catch (_: Exception) {
        null
    }

    /**
     * Пересчитывает лучшую физическую сеть. Если она сменилась — отдаём интерфейс libbox
     * и (когда сеть была и раньше) сбрасываем соединения: старые сокеты висят на
     * исчезнувшем интерфейсе и выглядят как «сервер умер».
     */
    private fun handlePhysicalNetworkChange(forceReset: Boolean = false) {
        val best = bestPhysicalNetwork() ?: return
        val newId = best.toString()
        val previous = lastNetworkId
        val changed = newId != previous
        if (!changed && !forceReset) return
        if (changed) {
            AppLog.i(TAG, "Физическая сеть: ${previous ?: "—"} -> $newId")
            lastNetworkId = newId
        }
        notifyDefaultInterface(best)
        if (isRunning() && (changed && previous != null || forceReset)) {
            onActiveNetworkChanged(previous ?: newId, newId)
        }
    }

    private fun notifyDefaultInterface(network: Network) {
        val listener = platformInterfaceListener ?: return
        val cm = vpnService.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return
        val name = try {
            cm.getLinkProperties(network)?.interfaceName
        } catch (_: Exception) {
            null
        } ?: return
        val index = try {
            NetworkInterface.getByName(name)?.index ?: 0
        } catch (_: Exception) {
            0
        }
        // isExpensive в v1.11 — это «сеть лимитная». Возможности сети могут быть
        // неизвестны (колбэк onAvailable до onCapabilitiesChanged): тогда считаем
        // сеть нелимитной, как и раньше вёл себя libbox без этого флага.
        val capabilities = physicalNetworks[network] ?: networkCapabilitiesOf(network)
        val metered = capabilities?.let {
            !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
        try {
            // InterfaceUpdateListener генерируется gomobile: вызываем по имени,
            // чтобы не зависеть от точного класса и сигнатуры в конкретной сборке AAR.
            val method = cachedUpdateInterfaceMethod
                ?: findUpdateInterfaceMethod(listener)?.also { cachedUpdateInterfaceMethod = it }
            if (method == null) {
                // Молчать нельзя: при смене API в libbox sing-box перестал бы видеть сеть.
                AppLog.w(TAG, "Метод updateDefaultInterface(...) не найден в libbox")
                return
            }
            val arguments = defaultInterfaceArguments(
                parameterCount = method.parameterTypes.size,
                interfaceName = name,
                interfaceIndex = index,
                metered = metered
            )
            if (arguments == null) {
                AppLog.w(
                    TAG,
                    "Неизвестная сигнатура updateDefaultInterface: " +
                        "${method.parameterTypes.size} аргументов"
                )
                return
            }
            method.invoke(listener, *arguments.toTypedArray())
        } catch (e: Exception) {
            AppLog.w(TAG, "Не удалось передать default interface в libbox", e)
        }
    }

    private fun packageNameForUid(uid: Int): String? {
        if (uid < 0) return null
        return try {
            vpnService.packageManager.getNameForUid(uid)
        } catch (_: Exception) {
            null
        }
    }

    private fun uidForPackage(pkg: String?): Int {
        if (pkg.isNullOrEmpty()) return -1
        return try {
            vpnService.packageManager.getPackageUid(pkg, 0)
        } catch (_: Exception) {
            -1
        }
    }

    private fun openTunInterface(): Int {
        // libbox может пересоздать TUN: прежний дескриптор закрываем, иначе утечка fd.
        // Обмен идёт под общим замком — stopTunnel() не должен «потерять» дескриптор.
        val previous = synchronized(resourceLock) {
            val old = tunInterface
            tunInterface = null
            old
        }
        try {
            previous?.close()
        } catch (_: Exception) {
        }

        // DNS VPN-интерфейса должен совпадать с DNS в конфиге sing-box (patchDnsForAdBlock):
        // при включённом AdGuard часть запросов иначе уходила бы в обычный резолвер.
        // В режиме «Только Smart DNS» — виртуальный адрес TUN (172.19.0.2), чтобы
        // Android не увидел у него поддержку DoT (порт 853) и не ушёл мимо Smart DNS;
        // сами запросы перехватит правило `protocol: dns -> dns-out`.
        val dnsAddress = when {
            isSmartDnsMode() -> SmartDnsConfigBuilder.TUN_DNS_ADDRESS
            isAdBlockDnsEnabled() -> SubscriptionParser.ADGUARD_DNS_ADDRESS
            else -> SubscriptionParser.DEFAULT_DNS_ADDRESS
        }

        val builder = createTunBuilder()
            .setSession("GoogleAutoTunnel")
            .setMtu(TUN_MTU)
            .addAddress("172.19.0.1", 30)
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer(dnsAddress)

        // Wi-Fi не лимитный: без этого Android помечал VPN-соединение «экономным»,
        // резал фоновый трафик и показывал предупреждение о лимитном подключении.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        val targetPackages = resolveAllowedPackages()
        if (isExcludeSplitMode()) {
            // exclude: через VPN идёт весь телефон, кроме отмеченных приложений.
            for (pkg in targetPackages) {
                if (pkg == vpnService.packageName) continue
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                    AppLog.w(TAG, "Пакет не найден: $pkg")
                }
            }
            // Свой процесс исключаем всегда: иначе трафик sing-box уходил бы
            // в собственный TUN и VPN зациклился бы сам на себя.
            try {
                builder.addDisallowedApplication(vpnService.packageName)
            } catch (e: Exception) {
                AppLog.e(TAG, "Не удалось исключить собственный процесс из туннеля", e)
            }
            AppLog.i(
                TAG,
                "Split-туннель (exclude): весь телефон, кроме ${targetPackages.size} приложений " +
                    "и самого VPN"
            )
        } else {
            var allowedCount = 0
            for (pkg in targetPackages) {
                try {
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                } catch (_: Exception) {
                    AppLog.w(TAG, "Пакет не найден: $pkg")
                }
            }
            if (allowedCount == 0) {
                // Fail-closed: пустой список не должен превращать per-app VPN в глобальный.
                // Оставлено как защита на случай, если целевые приложения удалили уже после
                // запуска туннеля (при старте startTunnel() такую ситуацию отклоняет сам).
                AppLog.e(TAG, "Нет доступных целевых приложений — туннелируем только свой процесс")
                try {
                    builder.addAllowedApplication(vpnService.packageName)
                } catch (_: Exception) {
                }
            }
        }

        val established = builder.establish() ?: throw IllegalStateException("Нет VPN-разрешения")
        // Публикуем дескриптор под общим замком: stopTunnel() должен видеть либо
        // уже готовый TUN, либо ни одного (тогда закрывать нечего). Если VPN успели
        // остановить, пока создавался TUN, дескриптор закрываем сами — иначе утечка fd.
        val accepted = synchronized(resourceLock) {
            if (!isRunning()) {
                false
            } else {
                tunInterface = established
                true
            }
        }
        if (!accepted) {
            try {
                established.close()
            } catch (_: Exception) {
            }
            throw IllegalStateException("Туннель остановлен во время создания TUN")
        }
        return established.fd
    }
}