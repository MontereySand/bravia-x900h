package dev.tvworkbench.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RemoteGuideTest {
    @Test fun keyFacesRemainLegibleAndInPhysicalOrder() {
        val device = InstrumentationRegistry.getInstrumentation()
        val context = device.targetContext
        val screen = Bitmap.createBitmap(1440, 920, Bitmap.Config.ARGB_8888)
        val surface = Color.rgb(20, 20, 25)
        screen.eraseColor(surface)
        device.runOnMainSync {
            val guide = RemoteGuide(context, true, RemoteMap(null) {})
            guide.layout(0, 0, screen.width, screen.height)
            guide.draw(Canvas(screen))
        }
        val keys = listOf(315, 345, 375, 405).map { screen.getPixel(it * 2, 154) }
        for (color in keys) {
            assertTrue((Color.luminance(color) + .05) / (Color.luminance(surface) + .05) >= 4.5)
        }
        val (yellow, blue, red, green) = keys
        assertTrue(Color.red(yellow) > Color.blue(yellow) && Color.green(yellow) > Color.blue(yellow))
        assertTrue(Color.blue(blue) > Color.green(blue) && Color.blue(blue) > Color.red(blue))
        assertTrue(Color.red(red) > Color.blue(red) && Color.red(red) > Color.green(red))
        assertTrue(Color.green(green) > Color.blue(green) && Color.green(green) > Color.red(green))
        File(context.cacheDir, "game-guide.png").outputStream().use {
            screen.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
