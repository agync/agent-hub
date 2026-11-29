package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class ViewerViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val store = ViewModelStore()

  /** Ends every view model while the test's main dispatcher is still set, as an activity would. */
  @After fun clear() = store.clear()

  @Test fun `a retried comment keeps its key, and a different comment gets its own`() = runTest {
    val rig = Fixtures.rig(backgroundScope).also { it.repo.refresh() }
    val vm = ViewModelProvider.create(store, viewModelFactory { initializer { ViewerViewModel(rig.repo, "ar1") } })["viewer", ViewerViewModel::class]
    vm.view.state.first { it is Load.Ready }
    rig.seeded.reachable = false
    vm.postComment("first", null) {}
    val k1 = vm.commentKey
    vm.postComment("first", null) {}
    assertEquals(k1, vm.commentKey)
    vm.postComment("something else", null) {}
    assertNotEquals(k1, vm.commentKey)
  }
}
