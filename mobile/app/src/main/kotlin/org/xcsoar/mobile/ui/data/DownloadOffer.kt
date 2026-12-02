// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.xcsoar.mobile.FlightData
import org.xcsoar.mobile.R

/** The size of the map and the terrain, before they download (D44). */
@Composable
fun DownloadOfferDialog(offer: FlightData.Offer, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = {
            Text(offer.around?.let { stringResource(R.string.offer_around, distance(it)) }
                     ?: stringResource(R.string.offer_route))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.offer_size, fileSize(offer.size)))
                if (offer.held > 0)
                    Text(stringResource(R.string.offer_held, fileSize(offer.held)))
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.download)) }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) {
                Text(stringResource(R.string.crew_not_now))
            }
        },
    )
}
