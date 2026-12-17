package com.maximerollin.aqualog.sharing

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/** The modules of [content]'s QR code, row by row; true is dark. Level M still reads with a smudge or a reflection. */
internal fun qrModules(content: String): List<List<Boolean>> {
    val matrix = Encoder.encode(content, ErrorCorrectionLevel.M, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
    return List(matrix.height) { y -> List(matrix.width) { x -> matrix.get(x, y).toInt() == 1 } }
}

/** Dark on white in both themes: many readers do not recognise an inverted code. The white border is part of it. */
@Composable
fun QrCode(content: String, description: String, modifier: Modifier = Modifier) {
    val modules = remember(content) { qrModules(content) }
    Canvas(
        modifier.semantics {
            contentDescription = description
            role = Role.Image
        }.background(Color.White, RoundedCornerShape(22.dp)).padding(20.dp).aspectRatio(1f),
    ) {
        // Whole pixels per module, so no hairline shows between two dark ones.
        val module = (size.minDimension / modules.size).toInt().coerceAtLeast(1).toFloat()
        val start = (size.minDimension - module * modules.size) / 2
        modules.forEachIndexed { y, row ->
            row.forEachIndexed { x, dark ->
                if (dark) drawRect(Color.Black, Offset(start + x * module, start + y * module), Size(module, module))
            }
        }
    }
}
