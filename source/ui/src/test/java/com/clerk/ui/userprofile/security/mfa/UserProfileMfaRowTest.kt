package com.clerk.ui.userprofile.security.mfa

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.clerk.base.BaseSnapshotTest
import kotlin.test.Test
import kotlin.test.assertEquals

class UserProfileMfaRowTest : BaseSnapshotTest() {

  @Test
  fun failureState_reportsErrorOnceAcrossRecomposition() {
    val reportedErrors = mutableListOf<String?>()
    val shownErrors = mutableListOf<UserProfileMfaViewModel.State.Error>()
    var recompositionTrigger by mutableIntStateOf(0)
    val failure = UserProfileMfaViewModel.State.Error("Unable to remove this method")

    paparazzi.snapshot {
      ReportMfaRowError(failure, onErrorShown = { shownErrors += it }) { reportedErrors += it }
      Text(recompositionTrigger.toString())
      LaunchedEffect(Unit) { recompositionTrigger++ }
    }

    assertEquals(listOf<String?>("Unable to remove this method"), reportedErrors)
    assertEquals(listOf(failure), shownErrors)
  }

  @Test
  fun idleState_reportsNothing() {
    val reportedErrors = mutableListOf<String?>()

    paparazzi.snapshot {
      ReportMfaRowError(UserProfileMfaViewModel.State.Idle) { reportedErrors += it }
    }

    assertEquals(emptyList(), reportedErrors)
  }
}
