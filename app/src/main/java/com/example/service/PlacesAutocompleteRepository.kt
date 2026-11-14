package com.example.service

import android.content.Context
import android.location.Location
import com.example.state.RouteDestination
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.AutocompleteSessionToken
import com.google.android.libraries.places.api.model.Place
import com.google.android.libraries.places.api.model.RectangularBounds
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.FindAutocompletePredictionsRequest
import com.google.android.libraries.places.api.net.PlacesClient
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

data class DestinationSuggestion(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceMeters: Int? = null
) {
    fun formattedDistanceMiles(): String? {
        val meters = distanceMeters ?: return null
        if (meters < 0) return null
        val miles = meters / 1609.344
        return if (miles < 10.0) {
            String.format(Locale.US, "%.1f mi", miles)
        } else {
            String.format(Locale.US, "%d mi", kotlin.math.round(miles).toInt())
        }
    }

    fun formattedSecondaryLine(): String {
        val dist = formattedDistanceMiles()
        return when {
            dist != null && secondaryText.isNotBlank() -> "$dist • $secondaryText"
            dist != null -> dist
            else -> secondaryText
        }
    }
}

/**
 * Shared Google Places SDK (New) Autocomplete & Place Details repository used across
 * Android Auto's SearchTemplate (`DestinationSearchScreen`) and the Phone Companion UI.
 * Manages `AutocompleteSessionToken` lifecycle and location origin/bias automatically.
 */
class PlacesAutocompleteRepository(context: Context) {

    private val appContext = context.applicationContext
    private var cachedClient: PlacesClient? = null
    private var sessionToken: AutocompleteSessionToken? = null

    private fun getOrCreateClient(): PlacesClient? {
        if (!MapsConfig.ensurePlacesInitialized(appContext)) {
            return null
        }
        return cachedClient ?: Places.createClient(appContext).also { cachedClient = it }
    }

    fun startNewSession() {
        sessionToken = AutocompleteSessionToken.newInstance()
    }

    private fun activeToken(): AutocompleteSessionToken {
        return sessionToken ?: AutocompleteSessionToken.newInstance().also { sessionToken = it }
    }

    suspend fun findAutocompleteSuggestions(
        query: String,
        originLocation: Location?
    ): Result<List<DestinationSuggestion>> {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return Result.success(emptyList())
        }
        val client = getOrCreateClient()
            ?: return Result.failure(IllegalStateException("Configure MAPS_API_KEY in Secrets to enable Places Autocomplete."))

        val builder = FindAutocompletePredictionsRequest.builder()
            .setQuery(trimmed)
            .setSessionToken(activeToken())

        originLocation?.let { loc ->
            val origin = LatLng(loc.latitude, loc.longitude)
            builder.setOrigin(origin)
            val latDelta = 0.25
            val lngDelta = 0.25
            builder.setLocationBias(
                RectangularBounds.newInstance(
                    LatLng((loc.latitude - latDelta).coerceAtLeast(-89.0), loc.longitude - lngDelta),
                    LatLng((loc.latitude + latDelta).coerceAtMost(89.0), loc.longitude + lngDelta)
                )
            )
        }

        return suspendCancellableCoroutine { cont ->
            client.findAutocompletePredictions(builder.build())
                .addOnSuccessListener { response ->
                    val list = response.autocompletePredictions.map { pred ->
                        DestinationSuggestion(
                            placeId = pred.placeId,
                            primaryText = pred.getPrimaryText(null).toString(),
                            secondaryText = pred.getSecondaryText(null).toString(),
                            distanceMeters = pred.distanceMeters
                        )
                    }
                    if (cont.isActive) cont.resume(Result.success(list))
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resume(Result.failure(err))
                }
        }
    }

    suspend fun resolvePlaceDestination(
        placeId: String,
        fallbackName: String = "",
        fallbackAddress: String = ""
    ): Result<RouteDestination> {
        val client = getOrCreateClient()
            ?: return Result.failure(IllegalStateException("Configure MAPS_API_KEY in Secrets to resolve destination details."))

        val fields = listOf(
            Place.Field.ID,
            Place.Field.DISPLAY_NAME,
            Place.Field.FORMATTED_ADDRESS,
            Place.Field.LOCATION
        )
        val token = activeToken()
        val fetchRequest = FetchPlaceRequest.builder(placeId, fields)
            .setSessionToken(token)
            .build()

        // Rotate session token after FetchPlace completes the autocomplete session
        sessionToken = null

        return suspendCancellableCoroutine { cont ->
            client.fetchPlace(fetchRequest)
                .addOnSuccessListener { response ->
                    val place = response.place
                    val loc = place.location
                    if (loc == null) {
                        if (cont.isActive) {
                            cont.resume(Result.failure(IllegalStateException("Coordinates unavailable for selected destination.")))
                        }
                        return@addOnSuccessListener
                    }
                    val dest = RouteDestination(
                        placeId = place.id ?: placeId,
                        name = place.displayName ?: fallbackName.ifBlank { "Selected Destination" },
                        address = place.formattedAddress ?: fallbackAddress,
                        lat = loc.latitude,
                        lng = loc.longitude
                    )
                    if (cont.isActive) cont.resume(Result.success(dest))
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resume(Result.failure(err))
                }
        }
    }
}
