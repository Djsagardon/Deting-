package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.theme.*
import com.example.util.AllIndianStatesAndUTs
import com.example.util.BondlyImageTier
import com.example.util.AvailableHobbies
import com.example.util.DobValidationResult
import com.example.util.DobValidator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.random.Random

import com.example.ui.viewmodel.OnboardingViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OnboardingProfileScreen(
    currentUserId: String,
    repository: BondlyRepository,
    initialProfile: UserProfile? = null,
    onboardingViewModel: OnboardingViewModel = viewModel(),
    onProfileCreated: (UserProfile) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // Bind ViewModel state once per UID; subsequent initialProfile updates NEVER reset step, fields, or uploads
    val uploadManager = remember(currentUserId, onboardingViewModel) {
        onboardingViewModel.bindUser(
            userId = currentUserId,
            initialProfile = initialProfile,
            repository = repository,
            appContext = context.applicationContext ?: context
        )
    }

    LaunchedEffect(currentUserId, initialProfile) {
        onboardingViewModel.bindUser(
            userId = currentUserId,
            initialProfile = initialProfile,
            repository = repository,
            appContext = context.applicationContext ?: context
        )
    }

    val uiState by onboardingViewModel.uiState.collectAsState()
    val photoSlots by uploadManager.slots.collectAsState()
    val isSequentialUploading by uploadManager.isSequentialUploading.collectAsState()

    val currentStep = uiState.currentStep
    val fullName = uiState.fullName
    val birthDay = uiState.birthDay
    val birthMonth = uiState.birthMonth
    val birthYear = uiState.birthYear
    val gender = uiState.gender
    val selectedState = uiState.selectedState
    val city = uiState.city
    val bio = uiState.bio
    val selectedHobbies = uiState.selectedHobbies
    val datingPreference = uiState.datingPreference
    val mobileNumber = uiState.mobileNumber
    val isMobileConfirmed = uiState.isMobileConfirmed
    val hasAcceptedRules = uiState.hasAcceptedRules
    val isSaving = uiState.isSaving
    val savingStatusMessage = uiState.savingStatusMessage
    val errorMessage = uiState.errorMessage

    var stateDropdownExpanded by remember { mutableStateOf(false) }

    // Step 2: Ephemeral in-app OTP session state
    var enteredOtpCode by remember { mutableStateOf("") }
    var generatedOtpCode by remember { mutableStateOf<String?>(null) }
    var otpExpiryTimestamp by remember { mutableLongStateOf(0L) }
    var otpCooldownSeconds by remember { mutableIntStateOf(0) }
    var failedOtpAttempts by remember { mutableIntStateOf(0) }
    var showInAppOtpBanner by remember { mutableStateOf(false) }
    var otpStatusMessage by remember { mutableStateOf<String?>(null) }
    var remainingSecondsToExpiry by remember { mutableIntStateOf(0) }

    // Live countdown timer for OTP expiry and cooldown
    LaunchedEffect(otpExpiryTimestamp, showInAppOtpBanner) {
        while (otpExpiryTimestamp > 0L) {
            val now = System.currentTimeMillis()
            val remaining = ((otpExpiryTimestamp - now) / 1000L).toInt()
            if (remaining <= 0) {
                remainingSecondsToExpiry = 0
                generatedOtpCode = null
                otpExpiryTimestamp = 0L
                showInAppOtpBanner = false
                otpStatusMessage = "Code expired. Please request a new code."
                break
            } else {
                remainingSecondsToExpiry = remaining
            }
            if (otpCooldownSeconds > 0) {
                otpCooldownSeconds--
            }
            delay(1000L)
        }
    }

    // Multi-photo picker launcher: Selects up to 5 photos in ONE operation and stays on Step 3
    val multiPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(5)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            onboardingViewModel.setErrorMessage(null)
            onboardingViewModel.onMultiplePhotosSelected(context, uris)
        }
    }

    // Single-photo picker launcher: Target slot index preserved in OnboardingViewModel
    val singlePhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            onboardingViewModel.setErrorMessage(null)
        }
        onboardingViewModel.onSinglePhotoSelected(context, uri)
    }

    BackHandler(enabled = currentStep > 1 && !isSaving) {
        onboardingViewModel.setCurrentStep(currentStep - 1)
    }

    Box(modifier = Modifier.fillMaxSize().background(CharcoalDark)) {
        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CharcoalDark)
                        .statusBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Complete Profile",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextWhite
                        )
                        Text(
                            text = "Step $currentStep of 5",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BondlyPink
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { currentStep / 5f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = BondlyPink,
                        trackColor = CharcoalCardElevated
                    )
                }
            },
            containerColor = CharcoalDark
        ) { innerPadding ->
            BondlyScreenContainer(
                innerPadding = innerPadding,
                maxWidth = 640.dp,
                imeAware = true
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                Box(modifier = Modifier.weight(1f)) {
                    when (currentStep) {
                        1 -> {
                            // =========================================================================
                            // STEP 1: PERSONAL INFORMATION & HOBBIES (MANDATORY GENDER, AGE >= 18, 36 STATES/UTs)
                            // =========================================================================
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    Text("Personal Details", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                    Text("Tell us about yourself to help compatible members find you.", fontSize = 13.sp, color = TextMuted)
                                }

                                item {
                                    Text("Full Name", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    OutlinedTextField(
                                        value = fullName,
                                        onValueChange = { onboardingViewModel.updateFullName(it) },
                                        placeholder = { Text("Enter your full name", color = TextMuted) },
                                        modifier = Modifier.fillMaxWidth().testTag("onboarding_name_input"),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = CharcoalCard,
                                            unfocusedContainerColor = CharcoalCard,
                                            focusedBorderColor = BondlyPink,
                                            unfocusedBorderColor = CharcoalBorder,
                                            focusedTextColor = TextWhite,
                                            unfocusedTextColor = TextWhite
                                        )
                                    )
                                }

                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "Date of Birth (DD / MM / YYYY)",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = BondlyPink
                                            )
                                            Text(
                                                "Enter Day / Month / Year (Must be 18+)",
                                                fontSize = 11.sp,
                                                color = TextMuted
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                val maxCal = Calendar.getInstance().apply {
                                                    add(Calendar.YEAR, -DobValidator.MIN_AGE_YEARS)
                                                }
                                                val initYear = birthYear.toIntOrNull()?.takeIf { it in 1900..maxCal.get(Calendar.YEAR) }
                                                    ?: (maxCal.get(Calendar.YEAR) - 4)
                                                val initMonthZero = (birthMonth.toIntOrNull()?.takeIf { it in 1..12 } ?: 1) - 1
                                                val initDay = birthDay.toIntOrNull()?.takeIf { it in 1..31 } ?: 1
                                                val picker = android.app.DatePickerDialog(
                                                    context,
                                                    { _, y, mZero, d ->
                                                        onboardingViewModel.updateBirthDate(
                                                            day = "%02d".format(d),
                                                            month = "%02d".format(mZero + 1),
                                                            year = "%04d".format(y)
                                                        )
                                                    },
                                                    initYear,
                                                    initMonthZero,
                                                    initDay
                                                )
                                                picker.datePicker.maxDate = maxCal.timeInMillis
                                                picker.show()
                                            },
                                            modifier = Modifier.testTag("onboarding_dob_picker_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.CalendarMonth,
                                                contentDescription = "Pick date of birth",
                                                tint = BondlyPink,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Calendar", color = BondlyPink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedTextField(
                                            value = birthDay,
                                            onValueChange = { onboardingViewModel.updateBirthDay(it) },
                                            label = { Text("Day", color = TextMuted, fontSize = 11.sp) },
                                            placeholder = { Text("DD", color = TextMuted) },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.weight(1f).testTag("onboarding_dob_day"),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = CharcoalCard,
                                                unfocusedContainerColor = CharcoalCard,
                                                focusedBorderColor = BondlyPink,
                                                unfocusedBorderColor = CharcoalBorder,
                                                focusedTextColor = TextWhite,
                                                unfocusedTextColor = TextWhite
                                            )
                                        )
                                        OutlinedTextField(
                                            value = birthMonth,
                                            onValueChange = { onboardingViewModel.updateBirthMonth(it) },
                                            label = { Text("Month", color = TextMuted, fontSize = 11.sp) },
                                            placeholder = { Text("MM", color = TextMuted) },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.weight(1f).testTag("onboarding_dob_month"),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = CharcoalCard,
                                                unfocusedContainerColor = CharcoalCard,
                                                focusedBorderColor = BondlyPink,
                                                unfocusedBorderColor = CharcoalBorder,
                                                focusedTextColor = TextWhite,
                                                unfocusedTextColor = TextWhite
                                            )
                                        )
                                        OutlinedTextField(
                                            value = birthYear,
                                            onValueChange = { onboardingViewModel.updateBirthYear(it) },
                                            label = { Text("Year", color = TextMuted, fontSize = 11.sp) },
                                            placeholder = { Text("YYYY", color = TextMuted) },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.weight(1.4f).testTag("onboarding_dob_year"),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = CharcoalCard,
                                                unfocusedContainerColor = CharcoalCard,
                                                focusedBorderColor = BondlyPink,
                                                unfocusedBorderColor = CharcoalBorder,
                                                focusedTextColor = TextWhite,
                                                unfocusedTextColor = TextWhite
                                            )
                                        )
                                    }
                                    val liveDobCheck = remember(birthDay, birthMonth, birthYear) {
                                        if (birthDay.isNotEmpty() && birthMonth.isNotEmpty() && birthYear.length == 4) {
                                            DobValidator.validate(birthDay, birthMonth, birthYear)
                                        } else {
                                            null
                                        }
                                    }
                                    if (liveDobCheck is DobValidationResult.Invalid) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = liveDobCheck.errorMessage,
                                            fontSize = 11.sp,
                                            color = WarningOrange
                                        )
                                    }
                                }

                                // MANDATORY GENDER SELECTION (None selected by default!)
                                item {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Gender", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("(Required • Tap to select)", fontSize = 11.sp, color = TextMuted)
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        listOf("Woman", "Man", "Non-binary").forEach { option ->
                                            val isSelected = gender == option
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(if (isSelected) BondlyPink else CharcoalCard)
                                                    .border(
                                                        width = if (isSelected) 2.dp else 1.dp,
                                                        color = if (isSelected) BondlyPink else CharcoalBorder,
                                                        shape = RoundedCornerShape(14.dp)
                                                    )
                                                    .clickable {
                                                        onboardingViewModel.updateGender(option)
                                                    }
                                                    .padding(vertical = 12.dp)
                                                    .testTag("gender_option_$option"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (isSelected) {
                                                        Icon(
                                                            Icons.Default.Check,
                                                            contentDescription = null,
                                                            tint = TextWhite,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                    }
                                                    Text(
                                                        text = option,
                                                        fontSize = 13.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSelected) TextWhite else TextLightGrey
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (gender.isEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Please manually select an option above to continue.",
                                            fontSize = 11.sp,
                                            color = WarningOrange
                                        )
                                    }
                                }

                                // LOOKING FOR SELECTION (Defaults to Everyone, distinct from user's own Gender)
                                item {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Looking For", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("(Who you'd like to meet)", fontSize = 11.sp, color = TextMuted)
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        listOf("Women", "Men", "Everyone").forEach { option ->
                                            val isSelected = datingPreference == option
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(if (isSelected) BondlyPink else CharcoalCard)
                                                    .border(
                                                        width = if (isSelected) 2.dp else 1.dp,
                                                        color = if (isSelected) BondlyPink else CharcoalBorder,
                                                        shape = RoundedCornerShape(14.dp)
                                                    )
                                                    .clickable {
                                                        onboardingViewModel.updateDatingPreference(option)
                                                    }
                                                    .padding(vertical = 12.dp)
                                                    .testTag("looking_for_option_$option"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (isSelected) {
                                                        Icon(
                                                            Icons.Default.Check,
                                                            contentDescription = null,
                                                            tint = TextWhite,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                    }
                                                    Text(
                                                        text = option,
                                                        fontSize = 13.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSelected) TextWhite else TextLightGrey
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Location: City & State (All 28 States + 8 UTs)
                                item {
                                    Text("City & State (28 States + 8 UTs)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                        OutlinedTextField(
                                            value = city,
                                            onValueChange = { onboardingViewModel.updateCity(it) },
                                            placeholder = { Text("City (e.g. Mumbai)", color = TextMuted) },
                                            modifier = Modifier.weight(1f).testTag("onboarding_city_input"),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = CharcoalCard,
                                                unfocusedContainerColor = CharcoalCard,
                                                focusedBorderColor = BondlyPink,
                                                unfocusedBorderColor = CharcoalBorder,
                                                focusedTextColor = TextWhite,
                                                unfocusedTextColor = TextWhite
                                            )
                                        )
                                        ExposedDropdownMenuBox(
                                            expanded = stateDropdownExpanded,
                                            onExpandedChange = { stateDropdownExpanded = !stateDropdownExpanded },
                                            modifier = Modifier.weight(1.2f)
                                        ) {
                                            OutlinedTextField(
                                                value = selectedState,
                                                onValueChange = {},
                                                readOnly = true,
                                                placeholder = { Text("Select your state", color = TextMuted) },
                                                trailingIcon = {
                                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = stateDropdownExpanded)
                                                },
                                                modifier = Modifier
                                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                                    .fillMaxWidth()
                                                    .testTag("onboarding_state_selector"),
                                                shape = RoundedCornerShape(14.dp),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedContainerColor = CharcoalCard,
                                                    unfocusedContainerColor = CharcoalCard,
                                                    focusedBorderColor = BondlyPink,
                                                    unfocusedBorderColor = CharcoalBorder,
                                                    focusedTextColor = TextWhite,
                                                    unfocusedTextColor = TextWhite
                                                )
                                            )
                                            ExposedDropdownMenu(
                                                expanded = stateDropdownExpanded,
                                                onDismissRequest = { stateDropdownExpanded = false },
                                                modifier = Modifier
                                                    .background(CharcoalCardElevated)
                                                    .heightIn(max = 300.dp)
                                            ) {
                                                AllIndianStatesAndUTs.forEach { st ->
                                                    DropdownMenuItem(
                                                        text = { Text(st, color = TextWhite) },
                                                        onClick = {
                                                            onboardingViewModel.updateSelectedState(st)
                                                            stateDropdownExpanded = false
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Bio
                                item {
                                    Text("About You (Bio)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    OutlinedTextField(
                                        value = bio,
                                        onValueChange = { onboardingViewModel.updateBio(it) },
                                        placeholder = { Text("Write a fun summary about yourself...", color = TextMuted) },
                                        modifier = Modifier.fillMaxWidth().height(90.dp).testTag("onboarding_bio_input"),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = CharcoalCard,
                                            unfocusedContainerColor = CharcoalCard,
                                            focusedBorderColor = BondlyPink,
                                            unfocusedBorderColor = CharcoalBorder,
                                            focusedTextColor = TextWhite,
                                            unfocusedTextColor = TextWhite
                                        )
                                    )
                                }

                                // Hobbies: At least 3 required
                                item {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Hobbies & Interests", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = BondlyPink)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "(Select at least 3 • Selected: ${selectedHobbies.size})",
                                            fontSize = 11.sp,
                                            color = if (selectedHobbies.size >= 3) OnlineGreen else WarningOrange
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        AvailableHobbies.forEach { hobby ->
                                            val isSel = selectedHobbies.contains(hobby)
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(if (isSel) BondlyPink.copy(alpha = 0.25f) else CharcoalCard)
                                                    .border(1.dp, if (isSel) BondlyPink else CharcoalBorder, RoundedCornerShape(12.dp))
                                                    .clickable {
                                                        onboardingViewModel.toggleHobby(hobby)
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (isSel) {
                                                        Icon(Icons.Default.Check, contentDescription = null, tint = BondlyPink, modifier = Modifier.size(12.dp))
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                    }
                                                    Text(hobby, fontSize = 12.sp, color = if (isSel) BondlyPink else TextLightGrey)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        2 -> {
                            // =========================================================================
                            // STEP 2: IN-APP MOBILE NUMBER CONFIRMATION (NO HARDCODED 1234!)
                            // =========================================================================
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("Mobile Number Confirmation", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                Text(
                                    "Used for account safety and recovery on Mini Match. This in-app confirmation validates your entered number.",
                                    fontSize = 13.sp,
                                    color = TextMuted
                                )

                                Spacer(modifier = Modifier.height(4.dp))

                                val isMobileFormatValid = mobileNumber.matches(Regex("^[6-9][0-9]{9}$"))
                                val showMobileFormatError = mobileNumber.isNotEmpty() && !isMobileFormatValid

                                OutlinedTextField(
                                    value = mobileNumber,
                                    onValueChange = { input ->
                                        if (input.length <= 10 && input.all { it.isDigit() }) {
                                            if (isMobileConfirmed && input != mobileNumber) {
                                                generatedOtpCode = null
                                                showInAppOtpBanner = false
                                            }
                                            onboardingViewModel.updateMobileNumber(input)
                                        }
                                    },
                                    placeholder = { Text("Enter 10-digit mobile number", color = TextMuted) },
                                    modifier = Modifier.fillMaxWidth().testTag("onboarding_mobile_input"),
                                    shape = RoundedCornerShape(14.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    isError = showMobileFormatError,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = CharcoalCard,
                                        unfocusedContainerColor = CharcoalCard,
                                        focusedBorderColor = BondlyPink,
                                        unfocusedBorderColor = CharcoalBorder,
                                        errorBorderColor = ErrorRed,
                                        focusedTextColor = TextWhite,
                                        unfocusedTextColor = TextWhite
                                    ),
                                    leadingIcon = { Icon(Icons.Filled.Phone, contentDescription = null, tint = BondlyPink) }
                                )

                                if (showMobileFormatError) {
                                    Text(
                                        text = "Please enter a valid 10-digit mobile number.",
                                        color = ErrorRed,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                    )
                                }

                                if (isMobileConfirmed) {
                                    // Successfully confirmed status
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = OnlineGreen.copy(alpha = 0.15f),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, OnlineGreen),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = OnlineGreen, modifier = Modifier.size(22.dp))
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text("Mobile Number Confirmed", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                                Text("Status: in_app_confirmed • Ready to continue", fontSize = 12.sp, color = OnlineGreen)
                                            }
                                        }
                                    }
                                } else {
                                    // Action to generate in-app code
                                    SecondaryButton(
                                        text = if (generatedOtpCode == null) "Generate In-App Confirmation Code" else "Resend Code (${if (otpCooldownSeconds > 0) "${otpCooldownSeconds}s" else "Ready"})",
                                        enabled = isMobileFormatValid && otpCooldownSeconds == 0,
                                        onClick = {
                                            val freshCode = Random.nextInt(100000, 999999).toString()
                                            generatedOtpCode = freshCode
                                            otpExpiryTimestamp = System.currentTimeMillis() + (120 * 1000L) // 2 minutes
                                            otpCooldownSeconds = 30
                                            failedOtpAttempts = 0
                                            enteredOtpCode = ""
                                            showInAppOtpBanner = true
                                            otpStatusMessage = "Code generated! See the top notification banner."
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    if (generatedOtpCode != null) {
                                        Card(
                                            shape = RoundedCornerShape(16.dp),
                                            colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, BondlyPink.copy(alpha = 0.5f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(16.dp),
                                                verticalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "Enter 6-Digit In-App Code",
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = TextWhite
                                                    )
                                                    Text(
                                                        text = if (remainingSecondsToExpiry > 0) "Expires in %02d:%02d".format(remainingSecondsToExpiry / 60, remainingSecondsToExpiry % 60) else "Expired",
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (remainingSecondsToExpiry > 20) BondlyPink else ErrorRed
                                                    )
                                                }

                                                OutlinedTextField(
                                                    value = enteredOtpCode,
                                                    onValueChange = {
                                                        if (it.length <= 6 && it.all { char -> char.isDigit() }) {
                                                            enteredOtpCode = it
                                                        }
                                                    },
                                                    placeholder = { Text("Enter 6-digit code", color = TextMuted) },
                                                    modifier = Modifier.fillMaxWidth().testTag("otp_input_field"),
                                                    shape = RoundedCornerShape(12.dp),
                                                    colors = OutlinedTextFieldDefaults.colors(
                                                        focusedContainerColor = CharcoalDark,
                                                        unfocusedContainerColor = CharcoalDark,
                                                        focusedBorderColor = BondlyPink,
                                                        unfocusedBorderColor = CharcoalBorder,
                                                        focusedTextColor = TextWhite,
                                                        unfocusedTextColor = TextWhite
                                                    ),
                                                    singleLine = true
                                                )

                                                PrimaryButton(
                                                    text = "Confirm Code",
                                                    enabled = enteredOtpCode.length == 6,
                                                    onClick = {
                                                        val now = System.currentTimeMillis()
                                                        if (now > otpExpiryTimestamp || generatedOtpCode == null) {
                                                            otpStatusMessage = "Code has expired. Please generate a new code."
                                                            enteredOtpCode = ""
                                                            return@PrimaryButton
                                                        }

                                                        if (enteredOtpCode == generatedOtpCode) {
                                                            onboardingViewModel.setMobileConfirmed(true)
                                                            generatedOtpCode = null
                                                            showInAppOtpBanner = false
                                                            otpStatusMessage = null
                                                            Toast.makeText(context, "Mobile number confirmed successfully!", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            failedOtpAttempts++
                                                            if (failedOtpAttempts >= 4) {
                                                                generatedOtpCode = null
                                                                showInAppOtpBanner = false
                                                                otpStatusMessage = "Too many incorrect attempts. Code revoked. Please request a new code."
                                                                enteredOtpCode = ""
                                                            } else {
                                                                val remaining = 4 - failedOtpAttempts
                                                                otpStatusMessage = "Incorrect code. $remaining attempt(s) remaining."
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }

                                    if (otpStatusMessage != null) {
                                        Text(
                                            text = otpStatusMessage ?: "",
                                            fontSize = 12.sp,
                                            color = if (isMobileConfirmed) OnlineGreen else ErrorRed
                                        )
                                    }
                                }
                            }
                        }

                        3 -> {
                            // =========================================================================
                            // STEP 3: EXACTLY 5 PHOTO SLOTS WITH SEQUENTIAL BACKGROUND UPLOAD
                            // =========================================================================
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("5 Profile Photos (Mandatory)", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                        Text("Select all 5 together or one by one. Uploads continue smoothly in the background.", fontSize = 12.sp, color = TextMuted)
                                    }
                                }

                                val failedSlots = photoSlots.filterIsInstance<PhotoSlotState.Failed>()
                                if (failedSlots.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = ErrorRed.copy(alpha = 0.15f),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, ErrorRed.copy(alpha = 0.6f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Upload Issue Detected", color = TextWhite, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                            Spacer(modifier = Modifier.height(4.dp))
                                            failedSlots.firstOrNull()?.errorMessage?.let { msg ->
                                                Text(msg, color = ErrorRed, fontSize = 11.sp, lineHeight = 15.sp)
                                            }
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Button(
                                                onClick = { uploadManager.retryAllFailed(context, currentUserId) },
                                                colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                                                shape = RoundedCornerShape(8.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                Text("Retry Failed Slots", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }

                                // Prominent Multi-Photo Selection Button (Selects up to 5 at once!)
                                Button(
                                    onClick = {
                                        multiPhotoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BondlyPink)
                                ) {
                                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = TextWhite)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Select Up to 5 Photos Together", fontWeight = FontWeight.Bold, color = TextWhite)
                                }

                                // Background sequential status banner (non-blocking — user can proceed to Step 4)
                                if (isSequentialUploading) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = CharcoalCard,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, BondlyPink.copy(alpha = 0.5f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = BondlyPink,
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = "Uploading in background (${uploadManager.countSuccessful()}/5 ready). You can tap Continue once 5 photos are selected.",
                                                fontSize = 11.sp,
                                                color = TextLightGrey
                                            )
                                        }
                                    }
                                }

                                // EXACTLY 5 PHOTO SLOTS
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(3),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(5) { idx ->
                                        val slotState = photoSlots.getOrElse(idx) { PhotoSlotState.Empty }
                                        val isPrimary = idx == 0

                                        Box(
                                            modifier = Modifier
                                                .aspectRatio(0.8f)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(CharcoalCard)
                                                .border(
                                                    width = 1.5.dp,
                                                    color = when (slotState) {
                                                        is PhotoSlotState.Success -> OnlineGreen
                                                        is PhotoSlotState.Uploading -> BondlyPink
                                                        is PhotoSlotState.Failed -> ErrorRed
                                                        is PhotoSlotState.Selected -> BondlyGold
                                                        is PhotoSlotState.Empty -> CharcoalBorder
                                                    },
                                                    shape = RoundedCornerShape(14.dp)
                                                )
                                                .clickable(enabled = slotState !is PhotoSlotState.Uploading) {
                                                    if (slotState is PhotoSlotState.Failed) {
                                                        uploadManager.retrySlot(context, idx, currentUserId)
                                                    } else {
                                                        onboardingViewModel.setTargetSingleSlotIndex(idx)
                                                        singlePhotoPickerLauncher.launch(
                                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                        )
                                                    }
                                                }
                                                .testTag("photo_slot_$idx"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            val displayUri = slotState.displayUrl
                                            if (displayUri != null) {
                                                BondlyNetworkImage(
                                                    model = displayUri,
                                                    contentDescription = "Photo ${idx + 1}",
                                                    tier = BondlyImageTier.CARD_THUMB,
                                                    contentScale = ContentScale.Crop,
                                                    showRetryOnError = true,
                                                    modifier = Modifier.fillMaxSize()
                                                )

                                                // State Overlays
                                                when (slotState) {
                                                    is PhotoSlotState.Uploading -> {
                                                        val progressFraction = (slotState.progressPercent / 100f).coerceIn(0.05f, 1f)
                                                        val label = slotState.statusLabel.ifBlank {
                                                            if (slotState.progressPercent > 0) "Uploading ${slotState.progressPercent}%" else "Uploading..."
                                                        }
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .background(Color.Black.copy(alpha = 0.58f)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                CircularProgressIndicator(
                                                                    progress = { progressFraction },
                                                                    modifier = Modifier.size(34.dp),
                                                                    color = BondlyPink,
                                                                    trackColor = Color.White.copy(alpha = 0.25f),
                                                                    strokeWidth = 3.dp
                                                                )
                                                                Spacer(modifier = Modifier.height(4.dp))
                                                                Text(
                                                                    text = label,
                                                                    fontSize = 9.sp,
                                                                    color = TextWhite,
                                                                    fontWeight = FontWeight.SemiBold
                                                                )
                                                            }
                                                        }
                                                    }

                                                    is PhotoSlotState.Selected -> {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .background(Color.Black.copy(alpha = 0.35f)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Text("Queued", fontSize = 10.sp, color = BondlyGold, fontWeight = FontWeight.Bold)
                                                        }
                                                    }

                                                    is PhotoSlotState.Success -> {
                                                        Surface(
                                                            modifier = Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(6.dp)
                                                                .size(22.dp),
                                                            shape = CircleShape,
                                                            color = OnlineGreen
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Icon(Icons.Filled.Check, contentDescription = "Uploaded", tint = TextWhite, modifier = Modifier.size(14.dp))
                                                            }
                                                        }
                                                    }

                                                    is PhotoSlotState.Failed -> {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .background(Color.Black.copy(alpha = 0.65f)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                Icon(Icons.Filled.Refresh, contentDescription = "Retry", tint = ErrorRed, modifier = Modifier.size(28.dp))
                                                                Spacer(modifier = Modifier.height(2.dp))
                                                                Text("Tap to Retry", fontSize = 9.sp, color = ErrorRed, fontWeight = FontWeight.Bold)
                                                            }
                                                        }
                                                    }

                                                    else -> {}
                                                }

                                                // Primary tag for slot 0
                                                if (isPrimary) {
                                                    Box(
                                                        modifier = Modifier
                                                            .align(Alignment.TopStart)
                                                            .padding(6.dp)
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(BondlyPink)
                                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                                    ) {
                                                        Text("PRIMARY", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                                    }
                                                }

                                                // Remove button to clear or replace any selected slot
                                                IconButton(
                                                    onClick = { uploadManager.clearSlot(idx, currentUserId) },
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(4.dp)
                                                        .size(24.dp)
                                                        .clip(CircleShape)
                                                        .background(Color.Black.copy(alpha = 0.65f))
                                                        .testTag("remove_photo_slot_$idx")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Close,
                                                        contentDescription = "Remove photo ${idx + 1}",
                                                        tint = TextWhite,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            } else {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Icon(Icons.Filled.AddAPhoto, contentDescription = null, tint = TextMuted, modifier = Modifier.size(24.dp))
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text("Slot ${idx + 1}", fontSize = 10.sp, color = TextMuted)
                                                }
                                            }
                                        }
                                    }
                                }

                                val uploadedCount = uploadManager.countSuccessful()
                                val readyOrInFlight = uploadManager.countReadyOrInFlight()
                                val inProgressCount = uploadManager.countInProgress()
                                val failedCount = uploadManager.countFailed()
                                Text(
                                    text = when {
                                        uploadedCount == 5 -> "All 5 photos successfully uploaded and ready!"
                                        failedCount > 0 -> "$uploadedCount / 5 uploaded • $failedCount failed (tap failed slot or Retry above)."
                                        readyOrInFlight == 5 && inProgressCount > 0 -> "$uploadedCount / 5 uploaded • $inProgressCount uploading in background. Tap Continue anytime!"
                                        else -> "$readyOrInFlight / 5 photos selected ($uploadedCount uploaded). Select all 5 to continue."
                                    },
                                    fontSize = 12.sp,
                                    color = when {
                                        uploadedCount == 5 -> OnlineGreen
                                        failedCount > 0 -> ErrorRed
                                        readyOrInFlight == 5 -> BondlyGold
                                        else -> TextMuted
                                    }
                                )
                            }
                        }

                        4 -> {
                            // =========================================================================
                            // STEP 4: LIVE SELFIE VERIFICATION (FREE ON-DEVICE ML KIT + ACTIVE LIVENESS)
                            // =========================================================================
                            val uploadedUrlsForFace = remember(photoSlots) {
                                photoSlots.mapNotNull { (it as? PhotoSlotState.Success)?.remoteUrl }
                            }
                            val stillUploadingFace = isSequentialUploading || photoSlots.any {
                                it is PhotoSlotState.Selected || it is PhotoSlotState.Uploading
                            }
                            FaceVerificationStepContent(
                                uploadedPhotoUrls = uploadedUrlsForFace,
                                photosStillUploading = stillUploadingFace,
                                initialStatus = uiState.faceVerificationStatus,
                                initialAttempts = uiState.faceVerificationAttempts,
                                onVerificationResult = { status, method, reason, attemptCount, consentGiven ->
                                    onboardingViewModel.updateFaceVerification(
                                        status = status,
                                        method = method,
                                        reason = reason,
                                        attempts = attemptCount,
                                        consentGiven = consentGiven
                                    )
                                }
                            )
                        }

                        5 -> {
                            // =========================================================================
                            // STEP 5: COMMUNITY RULES, LIVE BACKGROUND UPLOAD STATUS & FINAL ACTIVATION
                            // =========================================================================
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("Mini Match Community Code", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                Text("To ensure a respectful and secure space, all members agree to the following standards:", fontSize = 13.sp, color = TextMuted)

                                Card(
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, CharcoalBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        RuleItem("1. Zero Tolerance for Harassment", "Inappropriate messages, unsolicited media, and hate speech lead to permanent immediate bans.")
                                        RuleItem("2. Keep Communications on Mini Match", "Do not share phone numbers, social handles, or UPI links in public bios.")
                                        RuleItem("3. Mutual Consent & Respect", "Calling features unlock as you build genuine interaction. Respect each other's boundaries at all times.")
                                    }
                                }

                                // Live background photo upload status summary with inline Retry (never forces user back)
                                val uploadedCount = uploadManager.countSuccessful()
                                val inProgressCount = uploadManager.countInProgress()
                                val failedSlotsOnStep4 = photoSlots.filterIsInstance<PhotoSlotState.Failed>()

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = when {
                                        uploadedCount == 5 -> OnlineGreen.copy(alpha = 0.15f)
                                        failedSlotsOnStep4.isNotEmpty() -> ErrorRed.copy(alpha = 0.15f)
                                        else -> CharcoalCard
                                    },
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        when {
                                            uploadedCount == 5 -> OnlineGreen
                                            failedSlotsOnStep4.isNotEmpty() -> ErrorRed.copy(alpha = 0.7f)
                                            else -> BondlyPink.copy(alpha = 0.6f)
                                        }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (inProgressCount > 0 || isSequentialUploading) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    color = BondlyPink,
                                                    strokeWidth = 2.5.dp
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = when {
                                                        uploadedCount == 5 -> Icons.Filled.CheckCircle
                                                        failedSlotsOnStep4.isNotEmpty() -> Icons.Filled.ErrorOutline
                                                        else -> Icons.Filled.Info
                                                    },
                                                    contentDescription = null,
                                                    tint = when {
                                                        uploadedCount == 5 -> OnlineGreen
                                                        failedSlotsOnStep4.isNotEmpty() -> ErrorRed
                                                        else -> BondlyGold
                                                    },
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = when {
                                                        uploadedCount == 5 -> "All 5 photos uploaded and ready!"
                                                        inProgressCount > 0 || isSequentialUploading -> "Uploading photos in background ($uploadedCount / 5 confirmed)..."
                                                        failedSlotsOnStep4.isNotEmpty() -> "${failedSlotsOnStep4.size} photo upload(s) failed ($uploadedCount / 5 uploaded)"
                                                        else -> "Photos ready: $uploadedCount of 5 (All 5 required)"
                                                    },
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = TextWhite
                                                )
                                                if (failedSlotsOnStep4.isNotEmpty()) {
                                                    Text(
                                                        text = failedSlotsOnStep4.first().errorMessage,
                                                        fontSize = 11.sp,
                                                        color = ErrorRed
                                                    )
                                                }
                                            }
                                            if (failedSlotsOnStep4.isNotEmpty()) {
                                                TextButton(
                                                    onClick = {
                                                        onboardingViewModel.setErrorMessage(null)
                                                        uploadManager.retryAllFailed(context, currentUserId)
                                                    },
                                                    modifier = Modifier.testTag("step4_retry_photos_button")
                                                ) {
                                                    Text("Retry", color = BondlyPink, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                                }
                                            }
                                        }
                                        if (inProgressCount > 0 || isSequentialUploading) {
                                            val activeFraction = photoSlots
                                                .filterIsInstance<PhotoSlotState.Uploading>()
                                                .sumOf { it.progressPercent.coerceIn(0, 99) } / 100f
                                            val totalFraction = ((uploadedCount + activeFraction) / 5f).coerceIn(0.05f, 1f)
                                            LinearProgressIndicator(
                                                progress = { totalFraction },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(2.dp)),
                                                color = BondlyPink,
                                                trackColor = CharcoalCardElevated
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onboardingViewModel.setHasAcceptedRules(!hasAcceptedRules) }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = hasAcceptedRules,
                                        onCheckedChange = { onboardingViewModel.setHasAcceptedRules(it) },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = BondlyPink,
                                            uncheckedColor = CharcoalBorder,
                                            checkmarkColor = TextWhite
                                        )
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "I agree to follow the Mini Match Community Code and Safety Rules.",
                                        fontSize = 13.sp,
                                        color = TextWhite,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                if (isSaving && !savingStatusMessage.isNullOrBlank()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            color = BondlyPink,
                                            strokeWidth = 2.dp
                                        )
                                        Text(
                                            text = savingStatusMessage,
                                            fontSize = 12.sp,
                                            color = TextLightGrey
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom Navigation Buttons
                Column {
                    if (errorMessage != null) {
                        Text(
                            text = errorMessage,
                            fontSize = 12.sp,
                            color = ErrorRed,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (currentStep > 1) {
                            SecondaryButton(
                                text = "Back",
                                enabled = !isSaving,
                                onClick = {
                                    onboardingViewModel.setCurrentStep(currentStep - 1)
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        PrimaryButton(
                            text = when (currentStep) {
                                3 -> "Continue"
                                4 -> "Continue to Rules"
                                5 -> "Finish & Start Bonding"
                                else -> "Next"
                            },
                            isLoading = isSaving,
                            onClick = {
                                when (currentStep) {
                                    1 -> {
                                        if (fullName.isBlank()) {
                                            onboardingViewModel.setErrorMessage("Please enter your full name.")
                                            return@PrimaryButton
                                        }

                                        when (val dobCheck = DobValidator.validate(birthDay, birthMonth, birthYear)) {
                                            is DobValidationResult.Invalid -> {
                                                onboardingViewModel.setErrorMessage(dobCheck.errorMessage)
                                                return@PrimaryButton
                                            }
                                            is DobValidationResult.Valid -> Unit
                                        }

                                        if (gender.isBlank()) {
                                            onboardingViewModel.setErrorMessage("Please manually select your gender to proceed.")
                                            return@PrimaryButton
                                        }

                                        if (city.isBlank()) {
                                            onboardingViewModel.setErrorMessage("Please enter your city.")
                                            return@PrimaryButton
                                        }

                                        if (selectedState.isBlank()) {
                                            onboardingViewModel.setErrorMessage("Please select your state.")
                                            return@PrimaryButton
                                        }

                                        if (bio.trim().length < 5) {
                                            onboardingViewModel.setErrorMessage("Please write a short bio about yourself (at least 5 characters).")
                                            return@PrimaryButton
                                        }

                                        if (selectedHobbies.size < 3) {
                                            onboardingViewModel.setErrorMessage("Please select at least 3 hobbies or interests (currently ${selectedHobbies.size}).")
                                            return@PrimaryButton
                                        }

                                        onboardingViewModel.setCurrentStep(2)
                                    }

                                    2 -> {
                                        if (!mobileNumber.trim().matches(Regex("^[6-9][0-9]{9}$"))) {
                                            onboardingViewModel.setErrorMessage("Please enter a valid 10-digit mobile number.")
                                            return@PrimaryButton
                                        }
                                        if (!isMobileConfirmed) {
                                            onboardingViewModel.setErrorMessage("Please complete the in-app confirmation code verification above.")
                                            return@PrimaryButton
                                        }
                                        onboardingViewModel.setCurrentStep(3)
                                    }

                                    3 -> {
                                        // Navigate immediately to Step 4 (Live Selfie Verification) once 5 photos
                                        // are selected while uploads (and any needed retries) run in the background.
                                        val selectedOrActive = uploadManager.countSelectedOrActive()
                                        if (selectedOrActive < 5) {
                                            onboardingViewModel.setErrorMessage("Please select all 5 profile photos to continue ($selectedOrActive / 5 selected).")
                                            return@PrimaryButton
                                        }
                                        if (uploadManager.countFailed() > 0) {
                                            uploadManager.retryAllFailed(context, currentUserId)
                                        }
                                        onboardingViewModel.setCurrentStep(4)
                                    }

                                    4 -> {
                                        if (!com.example.verification.FaceVerificationStatus.isStepSatisfied(uiState.faceVerificationStatus)) {
                                            onboardingViewModel.setErrorMessage("Please complete the live selfie check or request manual review to continue.")
                                            return@PrimaryButton
                                        }
                                        onboardingViewModel.setCurrentStep(5)
                                    }

                                    5 -> {
                                        if (selectedState.isBlank()) {
                                            onboardingViewModel.setErrorMessage("Please select your state.")
                                            return@PrimaryButton
                                        }

                                        if (!mobileNumber.trim().matches(Regex("^[6-9][0-9]{9}$"))) {
                                            onboardingViewModel.setErrorMessage("Please enter a valid 10-digit mobile number.")
                                            return@PrimaryButton
                                        }

                                        if (!hasAcceptedRules) {
                                            onboardingViewModel.setErrorMessage("You must accept the Community Rules to continue.")
                                            return@PrimaryButton
                                        }

                                        if (!com.example.util.NetworkConnectivityManager.isConnected()) {
                                            onboardingViewModel.setErrorMessage("No internet connection. Please connect to the internet and try again.")
                                            return@PrimaryButton
                                        }

                                        if (uploadManager.countFailed() > 0) {
                                            onboardingViewModel.setErrorMessage("Some photos failed to upload. Tap Retry above before completing your profile.")
                                            return@PrimaryButton
                                        }

                                        if (uploadManager.countReadyOrInFlight() < 5) {
                                            onboardingViewModel.setErrorMessage("All 5 profile photos are required. Please select all 5 photos in Step 3.")
                                            return@PrimaryButton
                                        }

                                        onboardingViewModel.setSaving(true, "Finalizing photo uploads...")
                                        coroutineScope.launch {
                                            try {
                                                // If background uploads are still running, wait cleanly right here
                                                if (uploadManager.hasPendingUploads()) {
                                                    uploadManager.awaitPendingUploads()
                                                }

                                                if (!uploadManager.allUploaded()) {
                                                    val failed = uploadManager.countFailed()
                                                    val uploaded = uploadManager.countSuccessful()
                                                    onboardingViewModel.setSaving(false)
                                                    onboardingViewModel.setErrorMessage(
                                                        if (failed > 0) {
                                                            "$failed photo upload(s) failed ($uploaded / 5 uploaded). Tap Retry above to finish."
                                                        } else {
                                                            "All 5 photos must finish uploading before completing your profile ($uploaded / 5 uploaded)."
                                                        }
                                                    )
                                                    return@launch
                                                }

                                                val finalPhotoUrls = uploadManager.getSuccessfulUrls()
                                                if (finalPhotoUrls.size < 5) {
                                                    onboardingViewModel.setSaving(false)
                                                    onboardingViewModel.setErrorMessage("Could not verify all 5 uploaded photo URLs. Please check Step 3.")
                                                    return@launch
                                                }

                                                val dobValidation = DobValidator.validate(birthDay, birthMonth, birthYear)
                                                val baseProfile = uiState.baseProfile ?: initialProfile ?: UserProfile()
                                                val (finalDob, ageInt) = when (dobValidation) {
                                                    is DobValidationResult.Valid -> {
                                                        dobValidation.parsed.toStorageString() to dobValidation.parsed.age
                                                    }
                                                    is DobValidationResult.Invalid -> {
                                                        if (baseProfile.dob.isNotBlank() && baseProfile.age >= DobValidator.MIN_AGE_YEARS) {
                                                            baseProfile.dob to baseProfile.age
                                                        } else {
                                                            onboardingViewModel.setSaving(false)
                                                            onboardingViewModel.setErrorMessage(dobValidation.errorMessage)
                                                            return@launch
                                                        }
                                                    }
                                                }

                                                onboardingViewModel.setSaving(true, "Generating your permanent Member ID & saving profile...")
                                                val existingId = uiState.preservedMemberId.ifBlank { baseProfile.effectiveMemberId }

                                                val profileToSave = baseProfile.copy(
                                                    userId = currentUserId,
                                                    memberId = existingId,
                                                    publicUserId = existingId,
                                                    displayName = fullName.trim(),
                                                    dob = finalDob,
                                                    age = ageInt,
                                                    gender = gender.trim(),
                                                    state = selectedState.trim(),
                                                    city = city.trim(),
                                                    maskedMobileNumber = mobileNumber.trim(),
                                                    isMobileVerified = baseProfile.isMobileVerified,
                                                    mobileConfirmationStatus = if (baseProfile.isMobileVerified) "verified" else "in_app_confirmed",
                                                    profilePhotoUrls = finalPhotoUrls,
                                                    primaryPhotoUrl = finalPhotoUrls.firstOrNull().orEmpty(),
                                                    primaryPhotoIndex = 0,
                                                    totalPhotoCount = finalPhotoUrls.size,
                                                    bio = bio.trim(),
                                                    interests = selectedHobbies.toList(),
                                                    datingPreference = datingPreference,
                                                    rulesAccepted = true,
                                                    profileCompleted = true,
                                                    faceVerificationStatus = uiState.faceVerificationStatus.ifBlank { "not_started" },
                                                    faceVerificationMethod = uiState.faceVerificationMethod,
                                                    faceVerificationReason = uiState.faceVerificationReason.take(300),
                                                    faceVerificationAttempts = uiState.faceVerificationAttempts,
                                                    faceVerificationConsentAt = if (uiState.faceVerificationConsentGiven) {
                                                        baseProfile.faceVerificationConsentAt ?: com.google.firebase.Timestamp.now()
                                                    } else {
                                                        baseProfile.faceVerificationConsentAt
                                                    },
                                                    faceVerificationUpdatedAt = com.google.firebase.Timestamp.now(),
                                                    userLevel = maxOf(baseProfile.userLevel, 1)
                                                )
                                                val saveResult = repository.completeOnboardingProfile(profileToSave)
                                                onboardingViewModel.setSaving(false)
                                                saveResult.onSuccess { confirmedProfile ->
                                                    onProfileCreated(confirmedProfile)
                                                }.onFailure { err ->
                                                    onboardingViewModel.setErrorMessage(
                                                        com.example.util.BondlyErrorClassifier.getUserFriendlyMessage(err)
                                                    )
                                                }
                                            } catch (e: Exception) {
                                                onboardingViewModel.setSaving(false)
                                                onboardingViewModel.setErrorMessage(
                                                    com.example.util.BondlyErrorClassifier.getUserFriendlyMessage(e)
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("onboarding_next_button")
                        )
                    }
                }
            }
            }
        }

        // =========================================================================
        // TOP SLIDING IN-APP NOTIFICATION BANNER FOR 6-DIGIT CODE
        // =========================================================================
        AnimatedVisibility(
            visible = showInAppOtpBanner && generatedOtpCode != null,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(16.dp),
                shape = RoundedCornerShape(18.dp),
                color = CharcoalCardElevated,
                border = androidx.compose.foundation.BorderStroke(1.5.dp, BondlyPink),
                shadowElevation = 12.dp
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = CircleShape,
                                color = BondlyPink.copy(alpha = 0.2f),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Key, contentDescription = null, tint = BondlyPink, modifier = Modifier.size(18.dp))
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Mini Match In-App Code", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                                Text("Enter the code below to confirm your number", fontSize = 10.sp, color = TextMuted)
                            }
                        }

                        IconButton(
                            onClick = { showInAppOtpBanner = false },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close", tint = TextLightGrey, modifier = Modifier.size(16.dp))
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 6-Digit Code Display
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CharcoalDark)
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val formattedCode = generatedOtpCode?.chunked(1)?.joinToString("  ") ?: ""
                        Text(
                            text = formattedCode,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = BondlyGold,
                            letterSpacing = 4.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Expires in %02d:%02d".format(remainingSecondsToExpiry / 60, remainingSecondsToExpiry % 60),
                            fontSize = 11.sp,
                            color = if (remainingSecondsToExpiry > 20) BondlyPink else ErrorRed,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Tap X to hide banner",
                            fontSize = 10.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleItem(title: String, desc: String) {
    Column {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextWhite)
        Spacer(modifier = Modifier.height(2.dp))
        Text(desc, fontSize = 12.sp, color = TextLightGrey, lineHeight = 16.sp)
    }
}
