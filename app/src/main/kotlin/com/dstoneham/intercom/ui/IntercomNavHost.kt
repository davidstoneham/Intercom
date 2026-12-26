package com.dstoneham.intercom.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.dstoneham.intercom.ui.home.HomeScreen
import com.dstoneham.intercom.ui.pairing.PairingScreen
import com.dstoneham.intercom.ui.settings.SettingsScreen

private const val ROUTE_HOME = "home"
private const val ROUTE_PAIRING = "pairing"
private const val ROUTE_SETTINGS = "settings"

@Composable
fun IntercomNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = ROUTE_HOME) {
        composable(ROUTE_HOME) {
            HomeScreen(
                onPair = { nav.navigate(ROUTE_PAIRING) },
                onSettings = { nav.navigate(ROUTE_SETTINGS) },
            )
        }
        composable(ROUTE_PAIRING) {
            PairingScreen(onClose = { nav.popBackStack() })
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(onBack = { nav.popBackStack() })
        }
    }
}
