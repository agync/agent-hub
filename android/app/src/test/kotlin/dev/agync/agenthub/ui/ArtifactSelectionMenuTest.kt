package dev.agync.agenthub.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.ActionMode
import android.view.ActionProvider
import android.view.ContextMenu
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import androidx.test.core.app.ApplicationProvider
import dev.agync.agenthub.ui.screens.COMMENT_MENU_ID
import dev.agync.agenthub.ui.screens.DEFAULT_KEPT_TITLES
import dev.agync.agenthub.ui.screens.ReaderWebView
import dev.agync.agenthub.ui.screens.SelectionActionModeCallback
import dev.agync.agenthub.ui.screens.SelectionActionModeCallback2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtifactSelectionMenuTest {
  private val noopComment: (onDone: () -> Unit) -> Unit = {}

  @Test fun `adds Comment at order 0 with SHOW_AS_ACTION_ALWAYS when commenting is enabled`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    menu.add(Menu.NONE, android.R.id.selectAll, 2, "Select all")
    val mode = FakeActionMode(menu)
    val callback = SelectionActionModeCallback(FakeCallback()) { noopComment }

    assertTrue(callback.onCreateActionMode(mode, menu))
    val comment = menu.findItem(COMMENT_MENU_ID) as FakeMenuItem?
    assertNotNull(comment)
    assertEquals("Comment", comment!!.title)
    assertEquals(0, comment.order)
    assertEquals(MenuItem.SHOW_AS_ACTION_ALWAYS, comment.showAsActionFlags)
    assertEquals(COMMENT_MENU_ID, menu.getItem(0).itemId)
  }

  @Test fun `does not duplicate Comment when onPrepareActionMode runs repeatedly`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    val mode = FakeActionMode(menu)
    val callback = SelectionActionModeCallback(FakeCallback()) { noopComment }

    callback.onCreateActionMode(mode, menu)
    assertFalse(callback.onPrepareActionMode(mode, menu))
    assertFalse(callback.onPrepareActionMode(mode, menu))

    var commentCount = 0
    for (i in 0 until menu.size()) {
      if (menu.getItem(i).itemId == COMMENT_MENU_ID) commentCount++
    }
    assertEquals(1, commentCount)
    assertEquals(2, menu.size())
  }

  @Test fun `leaves menu untouched when commenting is disabled`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    menu.add(Menu.NONE, 201, 2, "Web search")
    menu.add(Menu.NONE, 202, 3, "Read aloud")
    menu.add(Menu.NONE, 203, 4, "Share")
    val mode = FakeActionMode(menu)
    val callback = SelectionActionModeCallback(FakeCallback()) { null }

    assertTrue(callback.onCreateActionMode(mode, menu))
    assertFalse(callback.onPrepareActionMode(mode, menu))

    assertNull(menu.findItem(COMMENT_MENU_ID))
    assertNotNull(menu.findItem(201))
    assertNotNull(menu.findItem(202))
    assertNotNull(menu.findItem(203))
    assertEquals(4, menu.size())
  }

  @Test fun `preserves Copy and Select all by id and title while removing extra actions`() {
    val menuById = FakeMenu()
    menuById.add(Menu.NONE, android.R.id.copy, 1, "Copy text")
    menuById.add(Menu.NONE, android.R.id.selectAll, 2, "All")
    menuById.add(Menu.NONE, 201, 3, "Web search")
    menuById.add(Menu.NONE, 202, 4, "Read aloud")
    menuById.add(Menu.NONE, 203, 5, "Share")
    val modeById = FakeActionMode(menuById)
    val callback = SelectionActionModeCallback(FakeCallback()) { noopComment }

    callback.onCreateActionMode(modeById, menuById)
    assertEquals(3, menuById.size())
    assertNotNull(menuById.findItem(COMMENT_MENU_ID))
    assertNotNull(menuById.findItem(android.R.id.copy))
    assertNotNull(menuById.findItem(android.R.id.selectAll))
    assertNull(menuById.findItem(201))
    assertNull(menuById.findItem(202))
    assertNull(menuById.findItem(203))

    val menuByTitle = FakeMenu()
    menuByTitle.add(Menu.NONE, 301, 1, "COPY")
    menuByTitle.add(Menu.NONE, 302, 2, "Select All")
    menuByTitle.add(Menu.NONE, 303, 3, "Web search")
    menuByTitle.add(Menu.NONE, 304, 4, "Read aloud")
    menuByTitle.add(Menu.NONE, 305, 5, "Share")
    val modeByTitle = FakeActionMode(menuByTitle)

    callback.onCreateActionMode(modeByTitle, menuByTitle)
    assertEquals(3, menuByTitle.size())
    assertNotNull(menuByTitle.findItem(COMMENT_MENU_ID))
    assertNotNull(menuByTitle.findItem(301))
    assertNotNull(menuByTitle.findItem(302))
    assertNull(menuByTitle.findItem(303))
    assertNull(menuByTitle.findItem(304))
    assertNull(menuByTitle.findItem(305))
  }

  @Test fun `finishes action mode only after comment selection callback completes`() {
    val menu = FakeMenu()
    val copyItem = menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    val mode = FakeActionMode(menu)
    val delegate = FakeCallback()
    var pendingDone: (() -> Unit)? = null
    var clicks = 0
    val callback = SelectionActionModeCallback(delegate) {
      { done: () -> Unit ->
        clicks++
        pendingDone = done
      }
    }

    callback.onCreateActionMode(mode, menu)
    val commentItem = menu.findItem(COMMENT_MENU_ID)!!

    assertTrue(callback.onActionItemClicked(mode, commentItem))
    assertEquals(1, clicks)
    assertEquals(0, delegate.clickedIds.size)
    assertFalse("ActionMode must stay active until selection capture finishes", mode.finished)

    pendingDone!!.invoke()
    assertTrue(mode.finished)

    assertTrue(callback.onActionItemClicked(mode, copyItem))
    assertEquals(listOf(android.R.id.copy), delegate.clickedIds)
  }

  @Test fun `updates menu when comment handler turns on before onPrepareActionMode`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    menu.add(Menu.NONE, 201, 2, "Share")
    val mode = FakeActionMode(menu)
    var handler: ((() -> Unit) -> Unit)? = null
    val callback = SelectionActionModeCallback(FakeCallback()) { handler }

    callback.onCreateActionMode(mode, menu)
    assertNull(menu.findItem(COMMENT_MENU_ID))
    assertNotNull(menu.findItem(201))

    handler = noopComment
    assertTrue(callback.onPrepareActionMode(mode, menu))
    assertNotNull(menu.findItem(COMMENT_MENU_ID))
    assertNull(menu.findItem(201))
  }

  @Test fun `removes stale Comment item when comment handler turns off before onPrepareActionMode`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, android.R.id.copy, 1, "Copy")
    menu.add(Menu.NONE, 201, 2, "Share")
    val mode = FakeActionMode(menu)
    var handler: ((() -> Unit) -> Unit)? = noopComment
    val callback = SelectionActionModeCallback(FakeCallback()) { handler }

    callback.onCreateActionMode(mode, menu)
    assertNotNull(menu.findItem(COMMENT_MENU_ID))
    assertNull(menu.findItem(201))

    handler = null
    assertTrue(callback.onPrepareActionMode(mode, menu))
    assertNull(menu.findItem(COMMENT_MENU_ID))
    assertNotNull(menu.findItem(android.R.id.copy))

    assertFalse(callback.onPrepareActionMode(mode, menu))
  }

  @Test fun `preserves localized Copy and Select all titles while removing unrelated items`() {
    val menu = FakeMenu()
    menu.add(Menu.NONE, 401, 1, "Kopieren")
    menu.add(Menu.NONE, 402, 2, "  ALLE AUSWÄHLEN  ")
    menu.add(Menu.NONE, 403, 3, "Websuche")
    menu.add(Menu.NONE, 404, 4, "Teilen")
    val mode = FakeActionMode(menu)
    val callback = SelectionActionModeCallback(
      FakeCallback(),
      keptTitles = DEFAULT_KEPT_TITLES + setOf("Kopieren", "Alle auswählen"),
    ) { noopComment }

    callback.onCreateActionMode(mode, menu)
    assertEquals(3, menu.size())
    assertNotNull(menu.findItem(COMMENT_MENU_ID))
    assertNotNull(menu.findItem(401))
    assertNotNull(menu.findItem(402))
    assertNull(menu.findItem(403))
    assertNull(menu.findItem(404))
  }

  @Test fun `wrapCallback returns already wrapped Callback and Callback2 unchanged`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val webView = ReaderWebView(context)

    val wrapped = webView.wrapCallback(FakeCallback())
    assertTrue(wrapped is SelectionActionModeCallback)
    assertSame(wrapped, webView.wrapCallback(wrapped))

    val wrapped2 = webView.wrapCallback(FakeCallback2())
    assertTrue(wrapped2 is SelectionActionModeCallback2)
    assertSame(wrapped2, webView.wrapCallback(wrapped2))
  }

  @Test fun `delegates onGetContentRect when wrapping ActionMode Callback2`() {
    val menu = FakeMenu()
    val mode = FakeActionMode(menu)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val view = View(context)
    val outRect = Rect()
    val delegate = FakeCallback2()
    val callback = SelectionActionModeCallback2(delegate) { noopComment }

    callback.onGetContentRect(mode, view, outRect)
    assertSame(mode, delegate.rectMode)
    assertSame(view, delegate.rectView)
    assertSame(outRect, delegate.rectOut)
    assertEquals(Rect(10, 20, 110, 60), outRect)
  }
}

private class FakeCallback : ActionMode.Callback {
  val clickedIds = mutableListOf<Int>()

  override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true

  override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

  override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
    clickedIds += item.itemId
    return true
  }

  override fun onDestroyActionMode(mode: ActionMode) = Unit
}

private class FakeCallback2 : ActionMode.Callback2() {
  var rectMode: ActionMode? = null
  var rectView: View? = null
  var rectOut: Rect? = null

  override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true

  override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

  override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false

  override fun onDestroyActionMode(mode: ActionMode) = Unit

  override fun onGetContentRect(mode: ActionMode?, view: View?, outRect: Rect?) {
    rectMode = mode
    rectView = view
    rectOut = outRect
    outRect?.set(10, 20, 110, 60)
  }
}

private class FakeActionMode(private val menuValue: Menu) : ActionMode() {
  var finished = false
  private var customViewValue: View? = null
  private var subtitleValue: CharSequence? = null
  private var titleValue: CharSequence? = null

  override fun finish() { finished = true }

  override fun getCustomView(): View? = customViewValue

  override fun getMenu(): Menu = menuValue

  override fun getMenuInflater(): MenuInflater = throw UnsupportedOperationException()

  override fun getSubtitle(): CharSequence? = subtitleValue

  override fun getTitle(): CharSequence? = titleValue

  override fun invalidate() = Unit

  override fun setCustomView(view: View?) { customViewValue = view }

  override fun setSubtitle(resId: Int) { subtitleValue = resId.toString() }

  override fun setSubtitle(subtitle: CharSequence?) { subtitleValue = subtitle }

  override fun setTitle(resId: Int) { titleValue = resId.toString() }

  override fun setTitle(title: CharSequence?) { titleValue = title }
}

private class FakeMenu : Menu {
  private val items = mutableListOf<FakeMenuItem>()

  override fun add(title: CharSequence?): MenuItem = add(Menu.NONE, Menu.NONE, Menu.NONE, title)

  override fun add(titleRes: Int): MenuItem = add(Menu.NONE, Menu.NONE, Menu.NONE, titleRes.toString())

  override fun add(groupId: Int, itemId: Int, order: Int, title: CharSequence?): MenuItem {
    val item = FakeMenuItem(groupId, itemId, order, title)
    items += item
    items.sortBy { it.order }
    return item
  }

  override fun add(groupId: Int, itemId: Int, order: Int, titleRes: Int): MenuItem =
    add(groupId, itemId, order, titleRes.toString())

  override fun addIntentOptions(
    groupId: Int,
    itemId: Int,
    order: Int,
    caller: ComponentName?,
    specifics: Array<Intent>?,
    intent: Intent?,
    flags: Int,
    outSpecificItems: Array<MenuItem>?,
  ): Int = 0

  override fun addSubMenu(title: CharSequence?): SubMenu = throw UnsupportedOperationException()

  override fun addSubMenu(titleRes: Int): SubMenu = throw UnsupportedOperationException()

  override fun addSubMenu(groupId: Int, itemId: Int, order: Int, title: CharSequence?): SubMenu =
    throw UnsupportedOperationException()

  override fun addSubMenu(groupId: Int, itemId: Int, order: Int, titleRes: Int): SubMenu =
    throw UnsupportedOperationException()

  override fun clear() { items.clear() }

  override fun close() = Unit

  override fun findItem(id: Int): MenuItem? = items.firstOrNull { it.itemId == id }

  override fun getItem(index: Int): MenuItem = items[index]

  override fun hasVisibleItems(): Boolean = items.any { it.isVisible }

  override fun isShortcutKey(keyCode: Int, event: KeyEvent?): Boolean = false

  override fun performIdentifierAction(id: Int, flags: Int): Boolean = false

  override fun performShortcut(keyCode: Int, event: KeyEvent?, flags: Int): Boolean = false

  override fun removeGroup(groupId: Int) { items.removeAll { it.groupId == groupId } }

  override fun removeItem(id: Int) {
    val index = items.indexOfFirst { it.itemId == id }
    if (index >= 0) items.removeAt(index)
  }

  override fun setGroupCheckable(group: Int, checkable: Boolean, exclusive: Boolean) = Unit

  override fun setGroupEnabled(group: Int, enabled: Boolean) {
    items.filter { it.groupId == group }.forEach { it.setEnabled(enabled) }
  }

  override fun setGroupVisible(group: Int, visible: Boolean) {
    items.filter { it.groupId == group }.forEach { it.setVisible(visible) }
  }

  override fun setQwertyMode(isQwerty: Boolean) = Unit

  override fun size(): Int = items.size
}

private class FakeMenuItem(
  private val groupIdValue: Int,
  private val itemIdValue: Int,
  private val orderValue: Int,
  private var titleValue: CharSequence?,
) : MenuItem {
  var showAsActionFlags: Int = 0
  private var visibleValue = true
  private var enabledValue = true
  private var checkableValue = false
  private var checkedValue = false
  private var condensedTitleValue: CharSequence? = null
  private var iconValue: Drawable? = null
  private var intentValue: Intent? = null
  private var actionViewValue: View? = null
  private var actionProviderValue: ActionProvider? = null
  private var alphaShortcut = 0.toChar()
  private var numericShortcut = 0.toChar()

  override fun collapseActionView(): Boolean = false

  override fun expandActionView(): Boolean = false

  override fun getActionProvider(): ActionProvider? = actionProviderValue

  override fun getActionView(): View? = actionViewValue

  override fun getAlphabeticShortcut(): Char = alphaShortcut

  override fun getGroupId(): Int = groupIdValue

  override fun getIcon(): Drawable? = iconValue

  override fun getIntent(): Intent? = intentValue

  override fun getItemId(): Int = itemIdValue

  override fun getMenuInfo(): ContextMenu.ContextMenuInfo? = null

  override fun getNumericShortcut(): Char = numericShortcut

  override fun getOrder(): Int = orderValue

  override fun getSubMenu(): SubMenu? = null

  override fun getTitle(): CharSequence? = titleValue

  override fun getTitleCondensed(): CharSequence? = condensedTitleValue

  override fun hasSubMenu(): Boolean = false

  override fun isActionViewExpanded(): Boolean = false

  override fun isCheckable(): Boolean = checkableValue

  override fun isChecked(): Boolean = checkedValue

  override fun isEnabled(): Boolean = enabledValue

  override fun isVisible(): Boolean = visibleValue

  override fun setActionProvider(actionProvider: ActionProvider?): MenuItem {
    actionProviderValue = actionProvider
    return this
  }

  override fun setActionView(view: View?): MenuItem {
    actionViewValue = view
    return this
  }

  override fun setActionView(resId: Int): MenuItem = this

  override fun setAlphabeticShortcut(alphaChar: Char): MenuItem {
    alphaShortcut = alphaChar
    return this
  }

  override fun setCheckable(checkable: Boolean): MenuItem {
    checkableValue = checkable
    return this
  }

  override fun setChecked(checked: Boolean): MenuItem {
    checkedValue = checked
    return this
  }

  override fun setEnabled(enabled: Boolean): MenuItem {
    enabledValue = enabled
    return this
  }

  override fun setIcon(icon: Drawable?): MenuItem {
    iconValue = icon
    return this
  }

  override fun setIcon(iconRes: Int): MenuItem = this

  override fun setIntent(intent: Intent?): MenuItem {
    intentValue = intent
    return this
  }

  override fun setNumericShortcut(numericChar: Char): MenuItem {
    numericShortcut = numericChar
    return this
  }

  override fun setOnActionExpandListener(listener: MenuItem.OnActionExpandListener?): MenuItem = this

  override fun setOnMenuItemClickListener(menuItemClickListener: MenuItem.OnMenuItemClickListener?): MenuItem = this

  override fun setShortcut(numericChar: Char, alphaChar: Char): MenuItem {
    numericShortcut = numericChar
    alphaShortcut = alphaChar
    return this
  }

  override fun setShowAsAction(actionEnum: Int) {
    showAsActionFlags = actionEnum
  }

  override fun setShowAsActionFlags(actionEnum: Int): MenuItem {
    showAsActionFlags = actionEnum
    return this
  }

  override fun setTitle(title: Int): MenuItem {
    titleValue = title.toString()
    return this
  }

  override fun setTitle(title: CharSequence?): MenuItem {
    titleValue = title
    return this
  }

  override fun setTitleCondensed(title: CharSequence?): MenuItem {
    condensedTitleValue = title
    return this
  }

  override fun setVisible(visible: Boolean): MenuItem {
    visibleValue = visible
    return this
  }
}
