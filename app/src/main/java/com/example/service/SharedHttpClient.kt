package com.example.service

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttpClient base providing a single unified connection pool and dispatcher thread pool
 * across TomTom Routing, Matrix Routing v2, Search v2, Reverse Geocoding, Traffic Incidents v5,
 * EV Charging Availability, SABRE direct feed, and OpenSky ADS-B overlays.
 */
object SharedHttpClient {

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(6, 2, TimeUnit.MINUTES))
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun clientWithTimeouts(
        connectTimeoutSec: Long = 7L,
        readTimeoutSec: Long = 10L
    ): OkHttpClient {
        return baseClient.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()
    }

    internal fun sharedConnectionPoolForTest(): ConnectionPool = baseClient.connectionPool
}
