package com.github.kr328.clash.service.store

import android.content.Context
import com.github.kr328.clash.common.store.Store
import com.github.kr328.clash.common.store.asStoreProvider
import com.github.kr328.clash.service.PreferenceProvider
import com.github.kr328.clash.service.model.AccessControlMode
import java.util.*

class ServiceStore(context: Context) {
    private val store = Store(
        PreferenceProvider
            .createSharedPreferencesFromContext(context)
            .asStoreProvider()
    )

    var activeProfile: UUID? by store.typedString(
        key = "active_profile",
        from = { if (it.isBlank()) null else UUID.fromString(it) },
        to = { it?.toString() ?: "" }
    )

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val bypassPrivateNetwork: Boolean = true

    var accessControlMode: AccessControlMode by store.enum(
        key = "access_control_mode",
        defaultValue = AccessControlMode.AcceptAll,
        values = AccessControlMode.values()
    )

    var accessControlPackages by store.stringSet(
        key = "access_control_packages",
        defaultValue = emptySet()
    )

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val dnsHijacking: Boolean = true

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val systemProxy: Boolean = true

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val allowBypass: Boolean = true

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val allowIpv6: Boolean = false

    // Fixed safe default (settings slim-down v2.11.48), no UI entry.
    val tunStackMode: String = "mixed"

    var dynamicNotification by store.boolean(
        key = "dynamic_notification",
        defaultValue = true
    )
}