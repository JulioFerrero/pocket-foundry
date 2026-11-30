package app.pocketfoundry.core.logs

import android.os.Build
import app.pocketfoundry.core.runtime.Runtime

object Phone {
    val label: String by lazy { label(Build.MANUFACTURER, Build.MODEL, Runtime.properties) }

    val name: String? by lazy { name(Build.MODEL, Runtime.properties) }

    /**
     * Where makers put the market name: Xiaomi, Redmi and POCO; OPPO, realme and OnePlus, then their older one; vivo
     * and iQOO; Huawei and Honor. The app may not read some of them.
     */
    private val PROPERTIES = listOf("ro.product.marketname", "ro.product.vendor.marketname",
                                    "ro.vendor.oplus.market.name", "ro.oppo.market.name", "ro.vivo.market.name",
                                    "ro.config.marketing_name")

    internal fun name(model: String, properties: Map<String, String>): String? =
        PROPERTIES.firstNotNullOfOrNull { properties[it]?.trim()?.ifEmpty { null } }
            ?.takeUnless { it.equals(model, ignoreCase = true) }

    internal fun label(maker: String, model: String, properties: Map<String, String>): String =
        "$maker $model" + name(model, properties)?.let { " ($it)" }.orEmpty()
}
