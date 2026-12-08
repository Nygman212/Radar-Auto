package com.example.service

import android.net.Uri
import androidx.core.content.FileProvider
import java.util.Locale

/**
 * Custom [FileProvider] that returns standards-compliant MIME types for `.gpx`
 * (`application/gpx+xml`) and `.geojson` (`application/geo+json`) exports instead of
 * Android's default `application/octet-stream` fallback.
 */
class RadarHudFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? {
        val name = uri.lastPathSegment?.lowercase(Locale.US).orEmpty()
        return when {
            name.endsWith(".gpx") -> GeospatialExportFormat.GPX.mimeType
            name.endsWith(".geojson") -> GeospatialExportFormat.GEOJSON.mimeType
            name.endsWith(".txt") -> "text/plain"
            else -> super.getType(uri)
        }
    }
}
