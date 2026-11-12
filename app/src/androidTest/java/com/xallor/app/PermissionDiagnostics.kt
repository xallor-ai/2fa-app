package com.xallor.app

import android.util.Xml
import androidx.test.uiautomator.UiDevice
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringWriter
import org.xmlpull.v1.XmlPullParser

/** Never persist window text, descriptions, hints or text-node contents. */
internal object PermissionDiagnostics {
    private val attributes=setOf("index","class","package","resource-id","bounds","clickable","enabled","focused",
        "focusable","scrollable","selected","password","checked","checkable","display-id","rotation")
    fun writeWindow(device:UiDevice,output:File) {
        val buffer=ByteArrayOutputStream();device.dumpWindowHierarchy(buffer)
        val raw=buffer.toByteArray()
        try {
            val parser=Xml.newPullParser().apply {setInput(ByteArrayInputStream(raw),"UTF-8")}
            val text=StringWriter();val writer=Xml.newSerializer().apply {setOutput(text);startDocument("UTF-8",true)}
            while(parser.eventType!=XmlPullParser.END_DOCUMENT) {
                when(parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        writer.startTag("",parser.name)
                        for(i in 0 until parser.attributeCount) {
                            val name=parser.getAttributeName(i)
                            if(name in attributes) writer.attribute("",name,parser.getAttributeValue(i))
                        }
                    }
                    XmlPullParser.END_TAG -> writer.endTag("",parser.name)
                }
                parser.next()
            }
            writer.endDocument();output.writeText(text.toString())
        } finally {raw.fill(0);buffer.reset();buffer.close()}
    }
}
