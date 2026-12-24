package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import kotlinx.coroutines.launch

val AllReportReasons = listOf(
    "Fake Profile",
    "Impersonation",
    "Harassment",
    "Inappropriate Photos",
    "Abusive Language",
    "Spam",
    "Scam or Fraud",
    "Underage User",
    "Threatening Behaviour",
    "Other"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportUserScreen(
    targetUid: String,
    targetName: String,
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val targetProfile by repository.observeProfile(targetUid).collectAsState(initial = null)
    val selectedReasons = remember { mutableStateListOf<String>() }
    var additionalMessage by remember { mutableStateOf("") }
    var alsoBlock by remember { mutableStateOf(true) }
    var isSubmitting by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Report Member",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.background)
            )
        },
        containerColor = palette.background
    ) { innerPadding ->
        BondlyScreenContainer(
            innerPadding = innerPadding,
            maxWidth = 640.dp,
            imeAware = true
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp)
            ) {
            item {
                Text(
                    text = "Report $targetName",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Select all reasons that apply. Your report is confidential and escalated to our Trust & Safety team.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted
                )
            }

            if (validationError != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.destructiveSoft,
                        border = BorderStroke(1.dp, ErrorRed),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(validationError!!, color = palette.textPrimary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Select Reason(s) *", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.brandPrimary)
                            if (selectedReasons.isNotEmpty()) {
                                Text("${selectedReasons.size} selected", style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        AllReportReasons.forEach { reason ->
                            val isChecked = selectedReasons.contains(reason)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (isChecked) selectedReasons.remove(reason)
                                        else {
                                            selectedReasons.add(reason)
                                            validationError = null
                                        }
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            selectedReasons.add(reason)
                                            validationError = null
                                        } else {
                                            selectedReasons.remove(reason)
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = palette.brandPrimary,
                                        uncheckedColor = palette.border,
                                        checkmarkColor = TextWhite
                                    )
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isChecked) palette.textPrimary else palette.textSecondary,
                                    fontWeight = if (isChecked) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    Text("Additional Message", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = additionalMessage,
                        onValueChange = { additionalMessage = it },
                        placeholder = { Text("Provide details about the incident (optional)...", color = palette.textMuted) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = palette.card,
                            unfocusedContainerColor = palette.card,
                            focusedBorderColor = palette.brandPrimary,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = palette.brandPrimary
                        )
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { alsoBlock = !alsoBlock }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = alsoBlock,
                        onCheckedChange = { alsoBlock = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = palette.brandPrimary,
                            uncheckedColor = palette.border,
                            checkmarkColor = TextWhite
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Also block $targetName immediately from discovering or contacting me",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(6.dp))
                PrimaryButton(
                    text = "Submit Report",
                    isLoading = isSubmitting,
                    enabled = !isSubmitting,
                    onClick = {
                        if (selectedReasons.isEmpty()) {
                            validationError = "Please select at least one reason to submit your report."
                            return@PrimaryButton
                        }

                        isSubmitting = true
                        validationError = null
                        coroutineScope.launch {
                            try {
                                val photoUrl = targetProfile?.profilePhotoUrls?.firstOrNull() ?: ""
                                val publicId = targetProfile?.effectiveMemberId ?: ""

                                val result = repository.submitReport(
                                    reportedUid = targetUid,
                                    reportedName = targetName,
                                    reasons = selectedReasons.toList(),
                                    details = additionalMessage.trim(),
                                    reportedPhotoUrl = photoUrl,
                                    reportedPublicId = publicId
                                )

                                if (alsoBlock) {
                                    repository.blockUser(targetUid)
                                }

                                result.onSuccess {
                                    isSubmitting = false
                                    Toast.makeText(
                                        context,
                                        "Report submitted successfully. Thank you for keeping Mini Match safe.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    onBack()
                                }.onFailure { error ->
                                    isSubmitting = false
                                    Toast.makeText(context, "Error: ${error.localizedMessage}", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: Exception) {
                                isSubmitting = false
                                Toast.makeText(context, "Failed to submit: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("submit_report_button")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        }
    }
}
