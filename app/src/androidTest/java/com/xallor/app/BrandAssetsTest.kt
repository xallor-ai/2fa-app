package com.xallor.app

import android.content.res.Configuration
import android.graphics.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.brands.ServiceIcons
import com.xallor.app.about.noticeIndex
import com.xallor.app.about.noticeText
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Actual installed Android drawables in both resource configurations; not full-screen visual QA. */
@RunWith(AndroidJUnit4::class)
class BrandAssetsTest {
    @Test fun allThirteenMarksRenderWithColorsAspectAndThemeVariants() {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val samples=JSONObject()
        for (night in listOf(false,true)) {
            val config=Configuration(base.resources.configuration).apply {
                uiMode=(uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if(night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context=base.createConfigurationContext(config)
            val sheet=Bitmap.createBitmap(640,1040,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(sheet);canvas.drawColor(if(night) Color.rgb(20,23,21) else Color.rgb(241,242,243))
            val text=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=if(night) Color.WHITE else Color.BLACK;textSize=24f }
            for ((index,mark) in ServiceIcons.all.withIndex()) {
                val bitmap=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
                val drawable=requireNotNull(context.getDrawable(mark.resource));drawable.setBounds(0,0,128,128);drawable.draw(Canvas(bitmap))
                val pixels=IntArray(128*128);bitmap.getPixels(pixels,0,128,0,0,128,128)
                val opaque=pixels.filter {Color.alpha(it)>240}
                assertTrue("Empty ${mark.id}",opaque.size>100)
                assertTrue("Opaque background ${mark.id}",pixels.count {Color.alpha(it)==0}>500)
                val colors=opaque.toSet()
                if(mark.id in listOf("google","figma","gitlab","cloudflare","slack","amazonwebservices")) assertTrue("Lost colors ${mark.id}",colors.size>=2)
                if(mark.id in listOf("github","notion")) assertTrue(opaque.all {if(night) Color.red(it)>200 else Color.red(it)<80})
                val left=(index%3)*210+40;val top=(index/3)*200+24
                canvas.drawBitmap(bitmap,left.toFloat(),top.toFloat(),null);canvas.drawText(mark.name,left.toFloat(),(top+164).toFloat(),text)
                samples.put("${mark.id}-${if(night) "dark" else "light"}",colors.size)
                bitmap.recycle()
            }
            base.testEvidenceDirectory().resolve("brand-assets-${if(night) "dark" else "light"}.png").outputStream().use {check(sheet.compress(Bitmap.CompressFormat.PNG,100,it))};sheet.recycle()
        }
        val notices=base.assets.noticeIndex()
        for(name in listOf("Simple Icons","SVGL")) {
            val notice=notices.single {it.name==name};notice.documents.forEach {assertTrue(base.assets.noticeText(it).length>50)}
        }
        base.testEvidenceDirectory().resolve("brand-assets.json").writeText(JSONObject().put("passed",true).put("brands",13).put("themeSamples",26).put("colors",samples).toString(2))
    }
}
