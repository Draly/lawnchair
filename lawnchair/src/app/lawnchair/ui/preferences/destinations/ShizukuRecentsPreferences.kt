package app.lawnchair.ui.preferences.destinations

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lawnchair.LawnchairApp
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.recents.DiagnosticLine
import app.lawnchair.recents.RecentsDiagnostic
import app.lawnchair.recents.RecentsTakeover
import app.lawnchair.recents.ShizukuBridge
import app.lawnchair.recents.ShizukuRecentsActivity
import app.lawnchair.recents.ShizukuState
import app.lawnchair.recents.TakeoverStrategy
import app.lawnchair.recents.descriptionRes
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.ListPreference
import app.lawnchair.ui.preferences.components.controls.ListPreferenceEntry
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import com.android.launcher3.R
import kotlinx.coroutines.launch

/**
 * Réglages des Récents de Lawnchair sans root : l'interrupteur, l'état de Shizuku et du service
 * d'accessibilité en direct, la méthode d'ouverture, un essai et le diagnostic.
 */
@Composable
fun ShizukuRecentsPreferences(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs2 = preferenceManager2()
    val enabledAdapter = prefs2.shizukuRecentsEnabled.getAdapter()
    val shizukuState by ShizukuBridge.state.collectAsStateWithLifecycle()
    var accessibilityBound by remember { mutableStateOf(LawnchairApp.instance.isAccessibilityServiceBound()) }
    var diagnostic by remember { mutableStateOf<List<DiagnosticLine>?>(null) }
    var diagnosticRunning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ShizukuBridge.start()
        accessibilityBound = LawnchairApp.instance.isAccessibilityServiceBound()
    }

    val strategyEntries = listOf(
        ListPreferenceEntry(TakeoverStrategy.OPEN_THEN_CLOSE) { stringResource(id = R.string.shizuku_recents_method_open_first) },
        ListPreferenceEntry(TakeoverStrategy.CLOSE_THEN_OPEN) { stringResource(id = R.string.shizuku_recents_method_close_first) },
    )
    val settleAdapter = prefs2.shizukuRecentsSettleMs.getAdapter()
    val settleEntries = listOf(
        ListPreferenceEntry(RecentsTakeover.SETTLE_CHOICES_MS[0]) { stringResource(id = R.string.shizuku_recents_settle_fast) },
        ListPreferenceEntry(RecentsTakeover.SETTLE_CHOICES_MS[1]) { stringResource(id = R.string.shizuku_recents_settle_balanced) },
        ListPreferenceEntry(RecentsTakeover.SETTLE_CHOICES_MS[2]) { stringResource(id = R.string.shizuku_recents_settle_careful) },
    )

    PreferenceGroup(
        heading = stringResource(id = R.string.shizuku_recents_group_label),
        modifier = modifier,
    ) {
        SwitchPreference(
            adapter = enabledAdapter,
            label = stringResource(id = R.string.shizuku_recents_switch_label),
            description = stringResource(id = R.string.shizuku_recents_switch_description),
        )
        ExpandAndShrink(visible = enabledAdapter.state.value) {
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                ClickablePreference(
                    label = stringResource(id = R.string.shizuku_recents_shizuku_label),
                    subtitle = stringResource(id = shizukuState.descriptionRes()),
                    onClick = {
                        when (shizukuState) {
                            ShizukuState.READY -> ShizukuBridge.refresh()
                            ShizukuState.PERMISSION_NEEDED -> ShizukuBridge.requestPermission()
                            else -> ShizukuBridge.openManager(context)
                        }
                    },
                )
                ClickablePreference(
                    label = stringResource(id = R.string.shizuku_recents_accessibility_label),
                    subtitle = stringResource(
                        id = if (accessibilityBound) {
                            R.string.shizuku_recents_accessibility_on
                        } else {
                            R.string.shizuku_recents_accessibility_off
                        },
                    ),
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )
                ListPreference(
                    adapter = prefs2.shizukuRecentsStrategy.getAdapter(),
                    entries = strategyEntries,
                    label = stringResource(id = R.string.shizuku_recents_method_label),
                )
                ListPreference(
                    adapter = settleAdapter,
                    entries = settleEntries,
                    label = stringResource(id = R.string.shizuku_recents_settle_label),
                    description = settleEntries.firstOrNull { it.value == settleAdapter.state.value }
                        ?.label?.invoke()
                        ?.let { stringResource(id = R.string.shizuku_recents_settle_description, it) },
                )
                ClickablePreference(
                    label = stringResource(id = R.string.shizuku_recents_test),
                    subtitle = stringResource(id = R.string.shizuku_recents_test_description),
                    onClick = { ShizukuRecentsActivity.start(context) },
                )
                ClickablePreference(
                    label = stringResource(id = R.string.shizuku_recents_diagnostic),
                    subtitle = stringResource(
                        id = if (diagnosticRunning) {
                            R.string.shizuku_recents_diagnostic_running
                        } else {
                            R.string.shizuku_recents_diagnostic_description
                        },
                    ),
                    onClick = {
                        if (!diagnosticRunning) {
                            diagnosticRunning = true
                            scope.launch {
                                diagnostic = RecentsDiagnostic.run(context)
                                diagnosticRunning = false
                                accessibilityBound = LawnchairApp.instance.isAccessibilityServiceBound()
                            }
                        }
                    },
                )
                diagnostic?.forEach { line ->
                    PreferenceTemplate(
                        title = { Text(text = line.label) },
                        description = { Text(text = line.value) },
                    )
                }
            }
        }
    }
}
