package com.example.service

import android.content.Context
import android.content.pm.PackageManager
import com.example.BuildConfig

/**
 * Resolves the Google Maps / Navigation / Places API key from BuildConfig (Secrets plugin)
 * with fallback to AndroidManifest meta-data placeholder.
 */
object MapsConfig {

    private const val PLACEHOLDER_PREFIX = "YOUR_"

    fun resolveApiKey(context: Context? = null): String {
        val buildConfigKey = BuildConfig.MAPS_API_KEY.trim()
        if (isValidKey(buildConfigKey)) {
            return buildConfigKey
        }
        if (context != null) {
            val metaKey = runCatching {
                val appInfo = context.packageManager.getApplicationInfo(
                    context.packageName,
                    PackageManager.GET_META_DATA
                )
                appInfo.metaData?.getString("com.google.android.geo.API_KEY")?.trim().orEmpty()
            }.getOrDefault("")
            if (isValidKey(metaKey)) {
                return metaKey
            }
        }
        return ""
    }

    fun isValidKey(key: String?): Boolean {
        if (key.isNullOrBlank()) return false
        return !key.startsWith(PLACEHOLDER_PREFIX)
    }

    fun ensurePlacesInitialized(context: Context): Boolean {
        if (com.google.android.libraries.places.api.Places.isInitialized()) {
            return true
        }
        val key = resolveApiKey(context)
        if (key.isBlank()) return false
        return runCatching {
            com.google.android.libraries.places.api.Places.initializeWithNewPlacesApiEnabled(
                context.applicationContext,
                key
            )
            com.google.android.libraries.places.api.Places.isInitialized()
        }.getOrDefault(false)
    }
}
