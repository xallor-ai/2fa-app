package com.xallor.app.brands

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun ServiceBrand(issuer: String, modifier: Modifier = Modifier, iconId: String? = null) {
    val mark = remember(issuer, iconId) { ServiceIcons.resolve(issuer, iconId) }
    // Fixed geometry, original fills and aspect ratio; theme variants are Android resources.
    Box(modifier.size(32.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (mark != null) Image(painterResource(mark.resource), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        // The fallback is a decorative logo, matching the fixed-size brand vectors.
        else Text(ServiceIcons.letter(issuer), fontWeight = FontWeight.Bold,
            fontSize = with(LocalDensity.current) {24.dp.toSp()}, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable internal fun IconChoice(issuer: String, selected: String?, enabled: Boolean, choose: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text("图标", fontSize = 14.sp); Spacer(Modifier.height(8.dp))
        Box {
            Surface(onClick = { open = true }, enabled = enabled, shape = RoundedCornerShape(13.dp),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "图标"; stateDescription = ServiceIcons.label(selected) }) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ServiceBrand(issuer, iconId = selected); Spacer(Modifier.width(12.dp))
                    Text(ServiceIcons.label(selected), Modifier.weight(1f))
                    Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
                }
            }
            DropdownMenu(open, { open = false }, Modifier.heightIn(max = 320.dp)) {
                (listOf(null to "自动识别") + ServiceIcons.all.map { it.id to it.name } + ("letter" to "字母图标")).forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name) },
                        leadingIcon = { ServiceBrand(issuer, iconId = id) },
                        modifier = Modifier.semantics { this.selected = id == selected || (id == null && selected == "auto") },
                        onClick = { choose(id); open = false })
                }
            }
        }
    }
}
