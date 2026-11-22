package com.example

import android.Manifest
import android.content.Context
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("RadarHUD", appName)
    }

    @Test
    fun `MainActivity RequestMultiplePermissions launcher handles 32-bit ActivityResultRegistry request codes without FragmentActivity 16-bit crash`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(ActivityCompat.RequestPermissionsRequestCodeValidator::class.java.isInstance(activity))

        val launcher = activity.activityResultRegistry.register(
            "test_permissions_launcher",
            ActivityResultContracts.RequestMultiplePermissions()
        ) {}

        // Trigger the exact >16-bit requestCode path used by rememberLauncherForActivityResult in DevicesScreen
        repeat(5) {
            launcher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.RECORD_AUDIO
                )
            )
        }
        controller.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
