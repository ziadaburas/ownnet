package com.owntek.ownnet.ui

import android.app.Application
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.DnsPreset
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.data.NetworkConfigRepository
import com.owntek.ownnet.vpn.NetVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class DnsTestResult(
    val primaryServer: String,
    val primaryLatencyMs: Long?,
    val secondaryServer: String,
    val secondaryLatencyMs: Long?
)

class NetworkConfigViewModel(app: Application) : AndroidViewModel(app) {

    val config: StateFlow<NetworkConfig> = NetworkConfigRepository.state(app)
    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    private val _isTestingDns = MutableStateFlow(false)
    val isTestingDns: StateFlow<Boolean> = _isTestingDns

    private val _dnsTestResult = MutableStateFlow<DnsTestResult?>(null)
    val dnsTestResult: StateFlow<DnsTestResult?> = _dnsTestResult

    private fun updateAndReload(
        rebuildTunnel: Boolean,
        transform: (NetworkConfig) -> NetworkConfig
    ) {
        val ctx = getApplication<Application>()
        NetworkConfigRepository.update(ctx, transform)
        if (NetVpnService.isRunning) {
            if (rebuildTunnel) {
                NetVpnService.reloadTunnelConfig()
            } else {
                NetVpnService.reloadRules()
            }
        }
    }

    // ===== MTU =====

    fun setCustomMtuEnabled(enabled: Boolean) = updateAndReload(rebuildTunnel = true) {
        it.copy(customMtuEnabled = enabled)
    }

    fun setCustomMtuValue(mtu: Int) {
        val clamped = mtu.coerceIn(NetworkConfig.MIN_MTU, NetworkConfig.MAX_MTU)
        val shouldRebuild = config.value.customMtuEnabled
        updateAndReload(rebuildTunnel = shouldRebuild) {
            it.copy(customMtuValue = clamped)
        }
    }

    fun applyMtuPreset(mtu: Int) {
        val clamped = mtu.coerceIn(NetworkConfig.MIN_MTU, NetworkConfig.MAX_MTU)
        updateAndReload(rebuildTunnel = true) {
            it.copy(customMtuEnabled = true, customMtuValue = clamped)
        }
    }

    fun resetMtuDefault() = updateAndReload(rebuildTunnel = true) {
        it.copy(customMtuEnabled = false, customMtuValue = NetworkConfig.DEFAULT_MTU)
    }

    // ===== DNS =====

    fun setCustomDnsEnabled(enabled: Boolean) = updateAndReload(rebuildTunnel = true) {
        it.copy(customDnsEnabled = enabled)
    }

    fun saveDnsServers(
        primaryV4: String,
        secondaryV4: String,
        customIpv6Enabled: Boolean,
        primaryV6: String,
        secondaryV6: String
    ) {
        val shouldRebuild = config.value.customDnsEnabled
        updateAndReload(rebuildTunnel = shouldRebuild) {
            it.copy(
                primaryDnsV4 = primaryV4.trim(),
                secondaryDnsV4 = secondaryV4.trim(),
                customIpv6DnsEnabled = customIpv6Enabled,
                primaryDnsV6 = primaryV6.trim(),
                secondaryDnsV6 = secondaryV6.trim()
            )
        }
    }

    fun applyDnsPreset(preset: DnsPreset) {
        _dnsTestResult.value = null
        updateAndReload(rebuildTunnel = true) {
            it.copy(
                customDnsEnabled = true,
                primaryDnsV4 = preset.primaryV4,
                secondaryDnsV4 = preset.secondaryV4,
                primaryDnsV6 = preset.primaryV6,
                secondaryDnsV6 = preset.secondaryV6
            )
        }
    }

    fun setForceRedirectDns53(enabled: Boolean) = updateAndReload(rebuildTunnel = false) {
        it.copy(forceRedirectDns53 = enabled)
    }

    fun setPrioritizeDnsPackets(enabled: Boolean) = updateAndReload(rebuildTunnel = false) {
        it.copy(prioritizeDnsPackets = enabled)
    }

    fun setAllowSystemDnsThroughFirewall(enabled: Boolean) = updateAndReload(rebuildTunnel = false) {
        it.copy(allowSystemDnsThroughFirewall = enabled)
    }

    fun setBlockDotPort853(enabled: Boolean) = updateAndReload(rebuildTunnel = false) {
        it.copy(blockDotPort853 = enabled)
    }

    fun setDnsTimeoutMs(timeoutMs: Int) = updateAndReload(rebuildTunnel = false) {
        it.copy(dnsTimeoutMs = timeoutMs.coerceIn(NetworkConfig.MIN_DNS_TIMEOUT_MS, NetworkConfig.MAX_DNS_TIMEOUT_MS))
    }

    fun resetDnsDefaults() {
        _dnsTestResult.value = null
        updateAndReload(rebuildTunnel = true) {
            it.copy(
                customDnsEnabled = false,
                primaryDnsV4 = "1.1.1.1",
                secondaryDnsV4 = "1.0.0.1",
                customIpv6DnsEnabled = false,
                primaryDnsV6 = "2606:4700:4700::1111",
                secondaryDnsV6 = "2606:4700:4700::1001",
                forceRedirectDns53 = true,
                prioritizeDnsPackets = true,
                allowSystemDnsThroughFirewall = true,
                blockDotPort853 = false,
                dnsTimeoutMs = 10_000
            )
        }
    }

    fun testDnsLatency(primary: String, secondary: String) {
        if (_isTestingDns.value) return
        val p1 = primary.trim()
        val p2 = secondary.trim()
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingDns.value = true
            val d1 = async { if (p1.isNotEmpty()) NetworkConfigRepository.testDnsLatencyMs(p1) else null }
            val d2 = async { if (p2.isNotEmpty()) NetworkConfigRepository.testDnsLatencyMs(p2) else null }
            _dnsTestResult.value = DnsTestResult(
                primaryServer = p1,
                primaryLatencyMs = d1.await(),
                secondaryServer = p2,
                secondaryLatencyMs = d2.await()
            )
            _isTestingDns.value = false
        }
    }

    fun startVpn() {
        val ctx = getApplication<Application>()
        val prepareIntent = runCatching { VpnService.prepare(ctx) }.getOrNull()
        if (prepareIntent == null) {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, NetVpnService::class.java).setAction(NetVpnService.ACTION_START)
            )
        } else {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                }
            )
        }
    }
}
