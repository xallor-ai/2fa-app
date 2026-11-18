package com.xallor.app

import android.util.Xml
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Actual Accessibility hierarchy -> redactor. Never writes the raw hierarchy. */
@RunWith(AndroidJUnit4::class)
class PermissionDiagnosticPrivacyTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun actualWindowContentIsRemovedBeforeDiagnosticExport() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="com.xallor.app.debug")
        rule.waitUntil(15000) {rule.onAllNodesWithText("Xallor",substring=true,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun attributes(bytes:ByteArray):Triple<Int,Int,Int> {
            val parser=Xml.newPullParser().apply {setInput(ByteArrayInputStream(bytes),"UTF-8")}
            var content=0;var bounds=0;var nonempty=0
            while(parser.eventType!=XmlPullParser.END_DOCUMENT) {
                if(parser.eventType==XmlPullParser.START_TAG) for(i in 0 until parser.attributeCount) {
                    val name=parser.getAttributeName(i)
                    if(name in setOf("text","content-desc","hint")) {content++;if(parser.getAttributeValue(i).isNotEmpty()) nonempty++}
                    if(name=="bounds") bounds++
                }
                parser.next()
            }
            return Triple(content,bounds,nonempty)
        }
        val buffer=ByteArrayOutputStream();device.dumpWindowHierarchy(buffer)
        val raw=buffer.toByteArray()
        try {val control=attributes(raw);assertTrue("Positive control requires actual UI content fields",control.first>0 && control.third>0)}
        finally {raw.fill(0);buffer.reset();buffer.close()}
        val output=context.testEvidenceDirectory().resolve("permission-redaction.xml")
        PermissionDiagnostics.writeWindow(device,output)
        val safe=output.readBytes();val checked=attributes(safe);safe.fill(0)
        assertEquals(0,checked.first);assertTrue("Structural diagnostic must remain useful",checked.second>0)
        context.testEvidenceDirectory().resolve("permission-redaction.json").writeText(JSONObject()
            .put("passed",true).put("actualWindow",true).put("positiveControlContentFieldsPresent",true)
            .put("exportedContentFields",checked.first).put("retainedBounds",checked.second).put("rawHierarchySaved",false).toString(2))
    }
}
