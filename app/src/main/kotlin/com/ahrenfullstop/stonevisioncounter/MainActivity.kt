package com.ahrenfullstop.stonevisioncounter

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ahrenfullstop.stonevisioncounter.camera.CameraScreen
import com.ahrenfullstop.stonevisioncounter.ui.HistoryScreen
import com.ahrenfullstop.stonevisioncounter.ui.ResultScreen
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            StoneCounterTheme {
                Surface(modifier = Modifier, color = Color.Black) {
                    AppNavHost()
                }
            }
        }
    }
}

@Composable
private fun StoneCounterTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}

private fun encodePath(path: String): String =
    URLEncoder.encode(path, StandardCharsets.UTF_8.toString())

private fun decodePath(encoded: String): String =
    URLDecoder.decode(encoded, StandardCharsets.UTF_8.toString())

@Composable
private fun AppNavHost() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "camera") {
        composable("camera") {
            CameraScreen(
                onPhotoCaptured = { file ->
                    navController.navigate("result/${encodePath(file.absolutePath)}")
                },
                onOpenHistory = { navController.navigate("history") },
            )
        }
        composable(
            route = "result/{photoPath}",
            arguments = listOf(navArgument("photoPath") { type = NavType.StringType }),
        ) { backStackEntry ->
            val encoded = backStackEntry.arguments?.getString("photoPath").orEmpty()
            val file = File(decodePath(encoded))
            ResultScreen(
                photoFile = file,
                onRetake = { navController.popBackStack() },
                onSaved = {
                    navController.popBackStack("camera", inclusive = false)
                },
            )
        }
        composable("history") {
            HistoryScreen(onBack = { navController.popBackStack() })
        }
    }
}
