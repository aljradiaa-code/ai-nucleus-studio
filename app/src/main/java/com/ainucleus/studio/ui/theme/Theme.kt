package com.ainucleus.studio.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val L = lightColorScheme(primary=Color(0xFF2563EB),onPrimary=Color.White,primaryContainer=Color(0xFFDBEAFE),onPrimaryContainer=Color(0xFF1E3A8A),secondary=Color(0xFF06B6D4),tertiary=Color(0xFF8B5CF6),background=Color(0xFFF8FAFC),onBackground=Color(0xFF0F172A),surface=Color(0xFFFFFFFF),onSurface=Color(0xFF0F172A),surfaceVariant=Color(0xFFF1F5F9),onSurfaceVariant=Color(0xFF475569),error=Color(0xFFDC2626),outline=Color(0xFFCBD5E1))
private val D = darkColorScheme(primary=Color(0xFF60A5FA),onPrimary=Color(0xFF0F172A),primaryContainer=Color(0xFF1E3A8A),onPrimaryContainer=Color(0xFFDBEAFE),secondary=Color(0xFF22D3EE),tertiary=Color(0xFFA78BFA),background=Color(0xFF0F172A),onBackground=Color(0xFFF1F5F9),surface=Color(0xFF1E293B),onSurface=Color(0xFFF1F5F9),surfaceVariant=Color(0xFF334155),onSurfaceVariant=Color(0xFFCBD5E1),error=Color(0xFFF87171),outline=Color(0xFF475569))

@Composable
fun AINucleusTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkTheme) D else L, typography = AppTypography, content = content)
}
