package dev.kitsunemask.phone

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.home.KitsuneModuleCheck

class PhoneActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) {
                darkColorScheme(
                    primary = Color(0xFFFFB2C1),
                    surface = Color(0xFF151214),
                    surfaceContainerLow = Color(0xFF241F22),
                    onSurfaceVariant = Color(0xFFD8C9CF),
                    secondaryContainer = Color(0xFF6D1738),
                    onSecondaryContainer = Color(0xFFFFDCE4),
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFFB20038),
                    surface = Color(0xFFFFF8FA),
                    surfaceContainerLow = Color(0xFFF8EDF1),
                    onSurfaceVariant = Color(0xFF5F4F56),
                    secondaryContainer = Color(0xFFFFD8E2),
                    onSecondaryContainer = Color(0xFF700026),
                )
            }
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { PhoneHome() }
            }
        }
    }
}

@Composable
private fun PhoneHome() {
    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(vertical = 8.dp),
            ) {
                Image(
                    painterResource(R.drawable.ic_magisk),
                    contentDescription = null,
                    modifier = Modifier.size(60.dp)
                        .background(colorResource(R.color.ic_launcher_background), CircleShape),
                )
                Column {
                    Text(
                        stringResource(R.string.phone_brand),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.phone_edition),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            dev.kitsunemask.bridge.compat.ClientRequests()
            InfoCard(stringResource(R.string.phone_device)) {
                Text(
                    stringResource(R.string.phone_os, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Fact(
                    stringResource(R.string.phone_arch),
                    Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { stringResource(R.string.phone_unknown) },
                )
                Fact(stringResource(R.string.phone_build), Build.TYPE)
                Text(
                    stringResource(R.string.phone_privacy),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            dev.kitsunemask.bridge.DebugAccessCard()
            KitsuneModuleCheck()
            InfoCard(stringResource(R.string.phone_scope)) {
                Text(stringResource(R.string.phone_adb), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.phone_system), style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                BuildConfig.VERSION_NAME,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label, Modifier.weight(0.42f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value, Modifier.weight(0.58f), textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
        )
    }
}
