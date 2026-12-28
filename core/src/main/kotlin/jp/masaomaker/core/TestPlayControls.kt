package jp.masaomaker.core

/** Test Play UI shared by the two original runtimes. */
internal object TestPlayControls {
    const val style = """<style>
html, body {
    margin: 0;
    height: 100%;
    overflow: hidden;
    background: #10232b;
    color: white;
    font: 16px sans-serif;
    touch-action: none;
}
html, body, button {
    -webkit-user-select: none;
    user-select: none;
    -webkit-touch-callout: none;
}
body {
    --pad: min(46vw, 38vh, 216px);
    display: grid;
    grid-template-columns: 1fr 1fr;
    grid-template-rows: minmax(0, 1fr) calc(var(--pad) + 16px);
    grid-template-areas: "game game" "directions actions";
    place-items: center;
}
@media (orientation: landscape) {
    body {
        /* Leave the full canvas height available on wide phones. */
        --pad: min(23vw, 80vh, clamp(144px, 50vw - 80vh - 16px, 216px));
        --side: calc(var(--pad) + 16px);
        grid-template-columns: var(--side) minmax(0, 1fr) var(--side);
        grid-template-rows: 100%;
        grid-template-areas: "directions game actions";
    }
}
/* Android 8 devices may still have a WebView without CSS math functions. */
@supports not (width: clamp(1px, 2px, 3px)) {
    body { --pad: 44vw }
    @media (orientation: landscape) { body { --pad: 20vw } }
}
#game {
    grid-area: game;
    place-self: stretch;
    min-width: 0;
    min-height: 0;
    overflow: hidden;
    display: flex;
    align-items: center;
    justify-content: center;
}
#game > canvas { display: block; image-rendering: pixelated }
#game > div { display: none }
#directions, #actions {
    display: grid;
    width: var(--pad);
    height: var(--pad);
    gap: min(1vw, 5px);
}
#directions {
    grid-area: directions;
    grid-template: ". up ." 1fr "left . right" 1fr ". down ." 1fr / 1fr 1fr 1fr;
}
#actions {
    grid-area: actions;
    height: calc(var(--pad) * 0.76);
    grid-template: "z x" 1fr "jump jump" 1fr / 1fr 1fr;
}
button {
    min-width: 0;
    min-height: 0;
    padding: 0;
    background: #244d55;
    color: white;
    border: 1px solid #7ae4cf;
    border-radius: 12px;
    font: 600 18px/1 sans-serif;
    font-size: clamp(16px, var(--pad) * 0.14, 26px);
    touch-action: none;
    -webkit-tap-highlight-color: transparent;
}
#directions button { font-size: clamp(18px, var(--pad) * 0.18, 34px) }
#jump { background: #7ae4cf; color: #10232b }
button:active, #jump:active { background: white; color: #10232b }
</style>"""

    const val layout = """
<div id="game"></div>
<div id="directions" role="group" aria-label="方向">
    <button style="grid-area:left" data-key="37" aria-label="左">←</button>
    <button style="grid-area:right" data-key="39" aria-label="右">→</button>
    <button style="grid-area:up" data-key="38" aria-label="上">↑</button>
    <button style="grid-area:down" data-key="40" aria-label="下">↓</button>
</div>
<div id="actions" role="group" aria-label="アクション">
    <button style="grid-area:z" data-key="90">Z</button>
    <button style="grid-area:x" data-key="88">X</button>
    <button style="grid-area:jump" id="jump" data-key="32">跳ぶ</button>
</div>
<script>
const gameArea = document.getElementById('game');
function fitGame() {
    const canvas = gameArea.querySelector('canvas');
    if (!canvas || !canvas.width || !canvas.height) return;
    const scale = Math.min(gameArea.clientWidth / canvas.width, gameArea.clientHeight / canvas.height);
    const width = Math.floor(canvas.width * scale) + 'px';
    const height = Math.floor(canvas.height * scale) + 'px';
    if (canvas.style.width !== width) canvas.style.width = width;
    if (canvas.style.height !== height) canvas.style.height = height;
}
window.addEventListener('resize', fitGame);
document.addEventListener('contextmenu', event => event.preventDefault());
document.addEventListener('selectstart', event => event.preventDefault());
document.querySelectorAll('button[data-key]').forEach(button => {
    const code = Number(button.dataset.key);
    const pointers = new Set();
    button.addEventListener('pointerdown', event => {
        event.preventDefault();
        button.setPointerCapture(event.pointerId);
        pointers.add(event.pointerId);
        if (pointers.size === 1) RuntimeInput.dispatch(code, true, 'Touch');
    });
    function release(event) {
        if (pointers.delete(event.pointerId) && pointers.size === 0) RuntimeInput.dispatch(code, false, 'Touch');
    }
    button.addEventListener('pointerup', release);
    button.addEventListener('pointercancel', release);
    button.addEventListener('lostpointercapture', release);
    window.addEventListener('blur', () => pointers.clear());
});
</script>"""
}
