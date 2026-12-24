package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import com.example.util.NetworkConnectivityManager
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

private const val DEFAULT_WEB_CLIENT_ID_FALLBACK = "148637707279-ls6kl35m66at95q60ufmdfgb8nf07tds.apps.googleusercontent.com"

private fun findActivity(context: Context): Activity? {
    var ctx = context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun AuthScreen(
    externalErrorMessage: String? = null,
    onAuthSuccess: (FirebaseUser) -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }

    var isAgeConfirmed by remember { mutableStateOf(false) }
    var isTermsAccepted by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember(externalErrorMessage) { mutableStateOf(externalErrorMessage) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        palette.background,
                        if (palette.isDark) CharcoalSurface else PorcelainCardElevated
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .border(2.dp, BondlyGradient, RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_mini_match_icon),
                    contentDescription = "Mini Match Logo",
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Mini Match",
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.ExtraBold,
                color = palette.textPrimary
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Authentic Dating & Meaningful Connections",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textMuted,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = palette.card),
                border = BorderStroke(1.dp, palette.border),
                elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 3.dp)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isAgeConfirmed = !isAgeConfirmed }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isAgeConfirmed,
                            onCheckedChange = { isAgeConfirmed = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = palette.brandPrimary,
                                uncheckedColor = palette.border,
                                checkmarkColor = TextWhite
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "I confirm I am 18 years of age or older",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary
                        )
                    }

                    HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isTermsAccepted = !isTermsAccepted }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isTermsAccepted,
                            onCheckedChange = { isTermsAccepted = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = palette.brandPrimary,
                                uncheckedColor = palette.border,
                                checkmarkColor = TextWhite
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "I accept Mini Match's Safety Rules & Community Guidelines",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary
                        )
                    }
                }
            }

            if (errorMessage != null) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.destructiveSoft,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorRed,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            val isOnline by NetworkConnectivityManager.isOnline.collectAsState()
            if (!isOnline) {
                Spacer(modifier = Modifier.height(14.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.brandPrimarySoft)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.WifiOff, contentDescription = null, tint = palette.brandPrimary)
                        Text(
                            text = "No internet connection. Please connect to the internet and try again.",
                            color = palette.textPrimary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            PrimaryButton(
                text = "Continue with Google",
                onClick = {
                    if (isLoading) return@PrimaryButton
                    if (!NetworkConnectivityManager.isConnected()) {
                        errorMessage = "No internet connection. Please connect to the internet and try again."
                        return@PrimaryButton
                    }
                    isLoading = true
                    errorMessage = null
                    val activity = findActivity(context)
                    if (activity == null) {
                        isLoading = false
                        errorMessage = "Cannot start Google Sign-In: Activity not found."
                        return@PrimaryButton
                    }

                    val resId = context.resources.getIdentifier("default_web_client_id", "string", context.getPackageName())
                    val clientId = if (resId != 0) {
                        context.getString(resId).trim().ifEmpty { DEFAULT_WEB_CLIENT_ID_FALLBACK }
                    } else {
                        DEFAULT_WEB_CLIENT_ID_FALLBACK
                    }

                    coroutineScope.launch {
                        try {
                            val googleIdOption = GetSignInWithGoogleOption.Builder(clientId)
                                .build()
                            val request = GetCredentialRequest.Builder()
                                .addCredentialOption(googleIdOption)
                                .build()

                            val result = credentialManager.getCredential(activity, request)
                            val cred = result.credential
                            val idToken = if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                                GoogleIdTokenCredential.createFrom(cred.data).idToken
                            } else {
                                cred.data.getString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN")
                                    ?: cred.data.getString("id_token")
                            }

                            if (!idToken.isNullOrEmpty()) {
                                val authCredential = GoogleAuthProvider.getCredential(idToken, null)
                                val authResult = Firebase.auth.signInWithCredential(authCredential).await()
                                val user = authResult.user
                                if (user != null) {
                                    onAuthSuccess(user)
                                } else {
                                    errorMessage = "Google authentication returned null user."
                                }
                            } else {
                                errorMessage = "Could not extract Google ID Token."
                            }
                        } catch (e: GetCredentialCancellationException) {
                            Log.i("BondlyAuth", "Google sign-in was cancelled by user.")
                        } catch (e: Exception) {
                            Log.e("BondlyAuth", "Sign in error: ${e.message}", e)
                            errorMessage = "Sign-in error: ${e.localizedMessage}"
                        } finally {
                            isLoading = false
                        }
                    }
                },
                enabled = isAgeConfirmed && isTermsAccepted,
                isLoading = isLoading,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = TextWhite
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("google_signin_button")
            )

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Protected by Google Sign-In & anti-harassment safety policies",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
