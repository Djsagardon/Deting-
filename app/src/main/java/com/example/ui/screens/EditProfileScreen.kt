package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import com.example.util.AllIndianStatesAndUTs
import com.example.util.BondlyErrorClassifier
import com.example.util.DobValidationResult
import com.example.util.DobValidator
import com.example.util.NetworkConnectivityManager
import kotlinx.coroutines.launch
import java.util.Calendar

val AvailableHobbies = listOf(
    "Cricket", "Bollywood", "Chai & Conversations", "Travel & Roadtrips", "Cooking & Foodie",
    "Fitness & Yoga", "Music & Concerts", "Reading", "Photography", "Tech & Gaming",
    "Art & Painting", "Pets & Animals", "Coffee & Cafes", "Dancing", "Movies & OTT"
)

val IndianStates = AllIndianStatesAndUTs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditProfileScreen(
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val userProfile by repository.observeProfile(currentUserId).collectAsState(initial = null)

    var displayName by remember { mutableStateOf("") }
    var birthMonth by remember { mutableStateOf("") }
    var birthDay by remember { mutableStateOf("") }
    var birthYear by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var selectedState by remember { mutableStateOf("") }
    var datingPreference by remember { mutableStateOf("Everyone") }
    var selectedHobbies by remember { mutableStateOf(setOf<String>()) }
    var isSaving by remember { mutableStateOf(false) }
    var stateDropdownExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(userProfile?.userId) {
        val p = userProfile ?: return@LaunchedEffect
        displayName = p.displayName
        val (d, m, y) = DobValidator.parseStoredDobToDmyStrings(p.dob)
        birthDay = d
        birthMonth = m
        birthYear = y
        gender = p.gender
        bio = p.bio
        city = p.city
        selectedState = p.state
        datingPreference = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(p.datingPreference)
        selectedHobbies = p.interests.toSet()
    }

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.card,
        unfocusedContainerColor = palette.card,
        focusedBorderColor = palette.brandPrimary,
        unfocusedBorderColor = palette.border,
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        cursorColor = palette.brandPrimary
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Edit Profile",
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
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            item {
                Text("Full Name", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_display_name_input"),
                    shape = RoundedCornerShape(16.dp),
                    colors = textFieldColors
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Date of Birth (DD / MM / YYYY)", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                        Text(
                            "Enter Day / Month / Year (Must be 18+)",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted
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
                                    birthDay = "%02d".format(d)
                                    birthMonth = "%02d".format(mZero + 1)
                                    birthYear = "%04d".format(y)
                                },
                                initYear,
                                initMonthZero,
                                initDay
                            )
                            picker.datePicker.maxDate = maxCal.timeInMillis
                            picker.show()
                        },
                        modifier = Modifier.testTag("edit_dob_picker_button")
                    ) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = "Pick date of birth", tint = palette.brandPrimary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Calendar", color = palette.brandPrimary)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = birthDay,
                        onValueChange = { birthDay = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Day") },
                        placeholder = { Text("DD", color = palette.textMuted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("edit_dob_day"),
                        shape = RoundedCornerShape(16.dp),
                        colors = textFieldColors
                    )
                    OutlinedTextField(
                        value = birthMonth,
                        onValueChange = { birthMonth = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Month") },
                        placeholder = { Text("MM", color = palette.textMuted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("edit_dob_month"),
                        shape = RoundedCornerShape(16.dp),
                        colors = textFieldColors
                    )
                    OutlinedTextField(
                        value = birthYear,
                        onValueChange = { birthYear = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("Year") },
                        placeholder = { Text("YYYY", color = palette.textMuted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1.4f).testTag("edit_dob_year"),
                        shape = RoundedCornerShape(16.dp),
                        colors = textFieldColors
                    )
                }
            }

            item {
                Text("Gender", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf("Woman", "Man", "Non-binary").forEach { option ->
                        val isSelected = gender.equals(option, ignoreCase = true)
                        Surface(
                            onClick = { gender = option },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("edit_gender_$option"),
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) palette.brandPrimary else palette.card,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) palette.brandPrimary else palette.border
                            )
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 12.dp)) {
                                Text(
                                    text = option,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) TextWhite else palette.textPrimary
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text("City & State", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = city,
                        onValueChange = { city = it },
                        singleLine = true,
                        placeholder = { Text("City", color = palette.textMuted) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("edit_city_input"),
                        shape = RoundedCornerShape(16.dp),
                        colors = textFieldColors
                    )

                    ExposedDropdownMenuBox(
                        expanded = stateDropdownExpanded,
                        onExpandedChange = { stateDropdownExpanded = !stateDropdownExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = selectedState.ifEmpty { "Select State" },
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = {
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = "Select state", tint = palette.textSecondary)
                            },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = textFieldColors
                        )
                        ExposedDropdownMenu(
                            expanded = stateDropdownExpanded,
                            onDismissRequest = { stateDropdownExpanded = false },
                            modifier = Modifier.background(palette.card)
                        ) {
                            IndianStates.forEach { st ->
                                DropdownMenuItem(
                                    text = { Text(st, color = palette.textPrimary) },
                                    onClick = {
                                        selectedState = st
                                        stateDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("About Me (Bio)", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                    Text(
                        text = "${bio.length}/400",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = bio,
                    onValueChange = { if (it.length <= 400) bio = it },
                    placeholder = { Text("Share a little about who you are and what you enjoy...", color = palette.textMuted) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(126.dp)
                        .testTag("edit_bio_input"),
                    shape = RoundedCornerShape(16.dp),
                    colors = textFieldColors
                )
            }

            item {
                Text("Looking For", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf("Women", "Men", "Everyone").forEach { pref ->
                        val isSelected = datingPreference == pref
                        Surface(
                            onClick = { datingPreference = pref },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) palette.brandPrimary else palette.card,
                            border = BorderStroke(1.dp, if (isSelected) palette.brandPrimary else palette.border)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 12.dp)) {
                                Text(
                                    text = pref,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) TextWhite else palette.textPrimary
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text("Hobbies & Interests", style = MaterialTheme.typography.labelLarge, color = palette.brandPrimary)
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AvailableHobbies.forEach { hobby ->
                        val isSelected = selectedHobbies.contains(hobby)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) palette.brandPrimarySoft else palette.card)
                                .border(
                                    1.dp,
                                    if (isSelected) palette.brandPrimary else palette.border,
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    selectedHobbies = if (isSelected) selectedHobbies - hobby else selectedHobbies + hobby
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = hobby,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) palette.brandPrimary else palette.textPrimary
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                PrimaryButton(
                    text = "Save Profile",
                    isLoading = isSaving,
                    onClick = {
                        val base = userProfile ?: return@PrimaryButton
                        if (displayName.isBlank()) {
                            Toast.makeText(context, "Display name cannot be empty", Toast.LENGTH_SHORT).show()
                            return@PrimaryButton
                        }
                        val effectiveGender = gender.ifBlank { base.gender }.trim()
                        if (effectiveGender.isBlank()) {
                            Toast.makeText(context, "Please select your gender", Toast.LENGTH_SHORT).show()
                            return@PrimaryButton
                        }
                        val hasAnyDobInput = birthDay.isNotBlank() || birthMonth.isNotBlank() || birthYear.isNotBlank()
                        val (resolvedDob, resolvedAge) = if (hasAnyDobInput) {
                            when (val dobCheck = DobValidator.validate(birthDay, birthMonth, birthYear)) {
                                is DobValidationResult.Valid -> dobCheck.parsed.toStorageString() to dobCheck.parsed.age
                                is DobValidationResult.Invalid -> {
                                    Toast.makeText(context, dobCheck.errorMessage, Toast.LENGTH_SHORT).show()
                                    return@PrimaryButton
                                }
                            }
                        } else if (base.dob.isNotBlank()) {
                            Toast.makeText(context, "Please enter a valid date of birth (DD / MM / YYYY).", Toast.LENGTH_SHORT).show()
                            return@PrimaryButton
                        } else {
                            base.dob to base.age
                        }

                        if (!NetworkConnectivityManager.isConnected()) {
                            Toast.makeText(context, "No internet connection. Please connect and try again.", Toast.LENGTH_SHORT).show()
                            return@PrimaryButton
                        }
                        isSaving = true
                        coroutineScope.launch {
                            val updated = base.copy(
                                displayName = displayName.trim(),
                                dob = resolvedDob,
                                age = resolvedAge,
                                gender = effectiveGender,
                                bio = bio.trim(),
                                city = city.trim(),
                                state = selectedState.trim(),
                                datingPreference = datingPreference,
                                interests = selectedHobbies.toList()
                            )
                            val saveResult = repository.saveProfile(updated)
                            isSaving = false
                            if (saveResult.isSuccess) {
                                Toast.makeText(context, "Profile updated successfully!", Toast.LENGTH_SHORT).show()
                                onBack()
                            } else {
                                val msg = BondlyErrorClassifier.getUserFriendlyMessage(saveResult.exceptionOrNull())
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_profile_button")
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
        }
    }
}
