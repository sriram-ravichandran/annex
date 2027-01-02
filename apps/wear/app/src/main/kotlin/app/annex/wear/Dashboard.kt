package app.annex.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.wear.compose.material.Text
import app.annex.core.ConnectionState
import kotlinx.coroutines.launch

internal val ConnectionState.title: String get() = when (this) {
    ConnectionState.ready -> "Connected"
    ConnectionState.connecting, ConnectionState.authenticating -> "Connecting"
    ConnectionState.discovering, ConnectionState.backoff -> "Waiting"
    ConnectionState.bluetooth_off -> "Bluetooth off"
    ConnectionState.unsupported -> "Unavailable"
    ConnectionState.needs_user_action -> "Check link"
    ConnectionState.idle -> "Offline"
}

@Composable internal fun Dashboard(
    connection: ConnectionState, inboxCount: Int, scroll: ScrollState, navigate: (String) -> Unit
) {
    val ready = connection == ConnectionState.ready
    val scope = rememberCoroutineScope()
    val top = { scope.launch { scroll.animateScrollTo(0) }; Unit }
    val below by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    BackHandler(enabled = below, onBack = top)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val height = maxHeight
        val width = maxWidth
        val density = LocalDensity.current
        val disc = (width * .215f).coerceIn(40.dp, 53.dp)
        var menuY by remember { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().rotary(scroll).verticalScroll(scroll),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Column(Modifier.fillMaxWidth().heightIn(min=height).onSizeChanged { menuY = it.height }
                .background(Brush.radialGradient(
                    listOf(Color(0xFF192B21), Color.Black),
                    center=Offset(with(density) { width.toPx()/2 }, 0f), radius=with(density) { height.toPx() * .62f }
                )).padding(top=height*.075f, bottom=height*.052f),
                horizontalAlignment=Alignment.CenterHorizontally, verticalArrangement=Arrangement.SpaceBetween) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Image(painterResource(R.drawable.annex_mark), "Annex", Modifier.size(26.dp).padding(1.dp))
                    Row(Modifier.clip(CircleShape)
                        .clickable(role=Role.Button,onClickLabel="Connection details") { navigate("link") }
                        .heightIn(min=44.dp).padding(horizontal=12.dp),
                        verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(6.dp).background(if (ready) Lime else Amber, CircleShape))
                        val label = if (connection == ConnectionState.idle || connection == ConnectionState.discovering)
                            "Connect" else connection.title
                        Text(label, color=if (ready) Lime else White, fontSize=14.sp, fontWeight=FontWeight.Medium)
                        if (!ready) Glyph(Symbol.Next,Amber,14.dp)
                    }
                }
                Row(Modifier.fillMaxWidth(.84f),horizontalArrangement=Arrangement.SpaceBetween) {
                    Shortcut("Inbox", Symbol.Bell, Sky, disc, inboxCount) { navigate("notifications") }
                    Shortcut("Music", Symbol.Music, Violet, disc) { navigate("music") }
                    Shortcut("Health", Symbol.Heart, Coral, disc) { navigate("health") }
                }
                Box(Modifier.heightIn(min=44.dp).clip(CircleShape).clickable(role=Role.Button) {
                    scope.launch { scroll.animateScrollTo(menuY) }
                }, contentAlignment=Alignment.Center) {
                    Row(Modifier.background(Surface,CircleShape).padding(horizontal=16.dp,vertical=8.dp),
                        horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                        Glyph(Symbol.Grid,Lime,16.dp)
                        Text("More",color=White,fontSize=13.sp,fontWeight=FontWeight.Medium)
                    }
                }
            }
            // Finish a swipe at a complete second screen, including on a round display.
            Column(Modifier.fillMaxWidth(.74f).heightIn(min=height)
                .padding(top=height*.046f,bottom=height*.166f),
                verticalArrangement=Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Heading("More",top)
                Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    Tile("Workout", Symbol.Run, Lime, height) { navigate("workout") }
                    Tile("Settings", Symbol.Settings, Sky, height) { navigate("settings") }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    Tile("Link", Symbol.Phone, Mint, height) { navigate("link") }
                    Tile("Sensors", Symbol.Pulse, Coral, height) { navigate("advanced") }
                }
            }
        }
    }
}

@Composable private fun RowScope.Tile(label: String, icon: Symbol, tint: Color, height: Dp, action: () -> Unit) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(Surface)
        .clickable(role=Role.Button,onClick=action).heightIn(min=(height * .25f).coerceAtLeast(48.dp))
        .padding(vertical=5.dp),verticalArrangement=Arrangement.spacedBy(2.dp,Alignment.CenterVertically),
        horizontalAlignment=Alignment.CenterHorizontally) {
        Glyph(icon,tint,21.dp)
        Text(label,color=White,fontWeight=FontWeight.Medium,fontSize=12.sp,textAlign=TextAlign.Center)
    }
}

@Composable private fun Shortcut(label: String, icon: Symbol, tint: Color, size: Dp, count: Int = 0, action: () -> Unit) {
    Column(Modifier.widthIn(min=48.dp).clip(RoundedCornerShape(12.dp)).clickable(role=Role.Button, onClick=action)
        .padding(vertical=3.dp), horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(size),contentAlignment=Alignment.Center) {
            Box(Modifier.fillMaxSize().background(tint.copy(alpha=.19f),CircleShape),contentAlignment=Alignment.Center) {
                Glyph(icon,tint,size*.49f)
            }
            if (count>0) Box(Modifier.align(Alignment.TopEnd).background(Lime,CircleShape).sizeIn(minWidth=16.dp,minHeight=16.dp),
                contentAlignment=Alignment.Center) {
                Text(if (count>9) "9+" else count.toString(), color=Ink, fontWeight=FontWeight.Bold, fontSize=10.sp)
            }
        }
        Text(label,color=White,fontSize=12.sp,fontWeight=FontWeight.Medium)
    }
}

@Composable internal fun MessageCard(note: WatchNotification, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(21.dp)).background(Surface)
        .clickable(role=Role.Button,onClick=open).padding(horizontal=14.dp,vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            Glyph(Symbol.Bell,Sky,14.dp)
            Text(note.app, color=Sky, fontSize=11.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if (note.title.isNotBlank()) Text(note.title, color=White,fontWeight=FontWeight.SemiBold,
            fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        if (note.message.isNotBlank()) Text(note.message,color=Muted,fontSize=12.sp,lineHeight=16.sp,
            maxLines=3,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun Player(media: MediaState, send: (Int) -> Unit) {
    val playing = media.playback.substringBefore(',') == "1" && !media.stale
    val toggle = when {
        2 in media.commands -> 2
        playing -> 1
        else -> 0
    }
    val title = if (media.stale) "No player" else media.title.ifBlank { "No track" }
    val artist = if (media.stale) "Start audio on iPhone" else media.artist.ifBlank { media.player }
    Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.fillMaxWidth()) {
        Text(title,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=White,maxLines=2,
            overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center)
        Text(artist,fontSize=12.sp,color=Violet,maxLines=1,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center)
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
            PlayerButton(media,4,Symbol.Prev,"Previous", send)
            PlayerButton(media,toggle,if (playing) Symbol.Pause else Symbol.Play,if (playing) "Pause" else "Play",send,true)
            PlayerButton(media,3,Symbol.Skip,"Next",send)
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            PlayerButton(media,6,Symbol.Minus,"Volume down",send)
            Glyph(Symbol.Sound,Muted,16.dp)
            PlayerButton(media,5,Symbol.Plus,"Volume up",send)
        }
    }
}

@Composable private fun PlayerButton(media: MediaState,id: Int,icon: Symbol,label: String,send: (Int)->Unit,primary: Boolean=false) {
    val enabled = !media.stale && id in media.commands
    Box(Modifier.size(if(primary) 52.dp else 44.dp).clip(CircleShape).semantics { contentDescription = label }
        .clickable(enabled=enabled,role=Role.Button) { send(id) },contentAlignment=Alignment.Center) {
        Box(Modifier.fillMaxSize(if(primary) 1f else .82f)
            .background(if (primary && enabled) Violet else Surface,CircleShape),contentAlignment=Alignment.Center) {
            Glyph(icon,if (!enabled) Color(0xFF646971) else if (primary) Ink else White, if (primary) 25.dp else 19.dp)
        }
    }
}
