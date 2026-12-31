package io.github.mario2712.locus.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mario2712.locus.R
import io.github.mario2712.locus.domain.model.Place
import io.github.mario2712.locus.domain.places.PlaceCandidates
import io.github.mario2712.locus.domain.reference.ReferenceData
import io.github.mario2712.locus.places.LocalPlaceSearch
import kotlinx.coroutines.launch

/**
 * Zugehörige Stadt wählen: mit Suche, Städte im selben Land zuerst und nach Entfernung sortiert,
 * andere Länder nur bei Suche. Mit Position gibt es „Automatisch ermitteln“ über die Online-Suche.
 */
@Composable
fun CityPickerDialog(
    cities: List<Place>,
    countryIso2: String,
    latitude: Double?,
    longitude: Double?,
    /** Ort, dessen Stadt gesucht wird (für „Automatisch ermitteln“); `null` = nicht anbieten. */
    autoFor: Place?,
    onDismiss: () -> Unit,
    onSelect: (Place?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var auto by remember { mutableStateOf<AutoState>(AutoState.Idle) }
    val controller = LocalPlaceSearch.current
    val scope = rememberCoroutineScope()

    fun distance(city: Place): Double? =
        if (latitude == null || longitude == null || city.latitude == null || city.longitude == null) null
        else PlaceCandidates.distanceMeters(latitude, longitude, city.latitude!!, city.longitude!!)

    val q = query.trim()
    val matches = cities.filter { q.isEmpty() || it.displayName.contains(q, true) || it.name.contains(q, true) }
    val (home, other) = matches.partition { it.countryIso2.equals(countryIso2, true) }
    val homeSorted = home.sortedWith(compareBy<Place>({ distance(it) ?: Double.MAX_VALUE }, { it.displayName.lowercase() }))
    val otherSorted = if (q.isEmpty() && home.isNotEmpty()) emptyList() else other.sortedBy { it.displayName.lowercase() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.place_parent_optional)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (autoFor != null && controller != null && autoFor.latitude != null) {
                    OutlinedButton(
                        enabled = auto != AutoState.Running,
                        onClick = {
                            auto = AutoState.Running
                            scope.launch {
                                val city = runCatching { controller.cityFor(autoFor) }.getOrNull()
                                if (city != null) onSelect(city) else auto = AutoState.NotFound
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(if (auto == AutoState.Running) R.string.city_auto_running else R.string.city_auto))
                    }
                    if (auto == AutoState.NotFound) {
                        Text(stringResource(R.string.city_auto_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(stringResource(R.string.editor_search)) }, modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(homeSorted, key = { it.id }) { city -> CityRow(city, distance(city), onSelect) }
                    if (otherSorted.isNotEmpty()) {
                        item(key = "other") {
                            if (homeSorted.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        }
                        items(otherSorted, key = { it.id }) { city -> CityRow(city, null, onSelect) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSelect(null) }) { Text(stringResource(R.string.action_none)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private enum class AutoState { Idle, Running, NotFound }

@Composable
private fun CityRow(city: Place, distanceMeters: Double?, onSelect: (Place?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onSelect(city) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(ReferenceData.countableCountry(city.countryIso2)?.flag ?: "")
        Text(city.displayName, Modifier.weight(1f))
        distanceMeters?.let {
            Text(
                if (it < 10_000) "%.1f km".format(it / 1000) else "${(it / 1000).toInt()} km",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
