package com.example.service

import android.net.Uri
import androidx.core.content.FileProvider
import java.util.Locale

/**
 * Custom [FileProvider] that returns explicit MIME types for plain-text GPX 1.1 exports (`.txt` ->
 * `text/plain`), legacy `.gpx` (`application/gpx+xml`), and `.geojson` (`application/geo+json`)
 * exports instead of Android's default `application/octet-stream` fallback.
 */
class RadarHudFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? {
        val name = uri.lastPathSegment?.lowercase(Locale.US).orEmpty()
        return when {
            name.endsWith(".txt") -> GeospatialExportFormat.GPX.mimeType
            name.endsWith(".gpx") -> "application/gpx+xml"
            name.endsWith(".geojson") -> GeospatialExportFormat.GEOJSON.mimeType
            else -> super.getType(uri)
        }
    }
}
