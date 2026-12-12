package org.imdtv.iptvtv.ui.search

import org.imdtv.iptvtv.ui.atStart
import org.imdtv.iptvtv.ui.atEnd
import org.imdtv.iptvtv.ui.OpenOnTap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R

/**
 * In-category search bar (Movies/Series): a focusable line that opens the system keyboard only on OK, so D-pad
 * moves past it freely. Up/Down leave it; the keyboard's Search key drops focus to the results below.
 */
@Composable
fun SearchBar(query: String, onQuery: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
              color: Color = Color.White, background: Color = Color(0x26FFFFFF),
              /** Left (-1) / Right (1) while not typing, instead of moving focus (Xcube: switch blade). */
              onSide: ((Int) -> Unit)? = null,
              /** Corner radius, text size and padding (Movies/Shows: the category tag's pill). */
              corner: androidx.compose.ui.unit.Dp = 14.dp, textSp: Float = 13f,
              padding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 5.dp),
              /** On the text field itself (a focus redirect, e.g. Up from a row, needs the focusable). */
              fieldFocus: androidx.compose.ui.focus.FocusRequester? = null) {
    var editing by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    OpenOnTap(interaction) { if (!editing) { editing = true; keyboard?.show() } }
    Row(
        modifier.background(background, RoundedCornerShape(corner))
            .border(if (corner < 14.dp) 1.5.dp else 2.dp, if (focused) color else Color.Transparent, RoundedCornerShape(corner))
            .padding(padding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_tab_search), null, tint = color, modifier = Modifier.size((textSp + 1).dp))
        Box(Modifier.padding(start = (textSp * .6f).dp)) {
            if (query.isEmpty()) Text(placeholder, fontSize = textSp.sp, color = color.copy(alpha = .7f), maxLines = 1)
            val (tfv, setTfv) = org.imdtv.iptvtv.ui.cursorValue(query, onQuery)
            org.imdtv.iptvtv.ui.ImeClosed(editing && focused) { editing = false }
            BasicTextField(
                tfv, setTfv, singleLine = true, readOnly = !editing, interactionSource = interaction,
                textStyle = androidx.tv.material3.LocalTextStyle.current.merge(TextStyle(color = color, fontSize = textSp.sp)), cursorBrush = SolidColor(color),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focus.moveFocus(FocusDirection.Down) }),
                modifier = (if (fieldFocus != null) Modifier.focusRequester(fieldFocus) else Modifier).onFocusChanged {
                    // The first report is "not focused" (on first layout); only a real loss ends typing.
                    if (focused && !it.isFocused) editing = false
                    focused = it.isFocused
                }.onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionDown -> { focus.moveFocus(FocusDirection.Down); true }
                        Key.DirectionUp -> { focus.moveFocus(FocusDirection.Up); true }
                        // Not typing: the read-only field would swallow Left/Right as cursor moves.
                        // Typing: the arrows move the cursor until it reaches that end, then leave as usual.
                        Key.DirectionLeft, Key.DirectionRight -> if (editing && !(if (e.key == Key.DirectionLeft) tfv.atStart() else tfv.atEnd())) false else {
                            val left = e.key == Key.DirectionLeft
                            // With onSide (Xcube) always switch: Right's 2D search would otherwise land on a poster below.
                            if (onSide != null) { if (e.nativeKeyEvent.repeatCount == 0) onSide(if (left) -1 else 1) }
                            else focus.moveFocus(if (left) FocusDirection.Left else FocusDirection.Right)
                            true
                        }
                        Key.DirectionCenter, Key.Enter -> if (editing) false else { editing = true; keyboard?.show(); true }
                        else -> false
                    }
                },
            )
        }
    }
}
