package com.claudedev.app.minios

/** Small HTML/JS apps the Mini OS package manager can install. */
object StarterApps {
    private const val STYLE = """
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
 body{font-family:sans-serif;background:#1f1e1d;color:#f5f4ef;margin:0;padding:16px}
 button{background:#d97757;color:#fff;border:0;border-radius:8px;padding:12px;font-size:18px;margin:4px}
 input{background:#2b2a27;color:#fff;border:1px solid #555;border-radius:8px;padding:10px;font-size:16px;width:70%}
 li{padding:6px 0}
</style>"""

    fun blank(name: String) = """<!DOCTYPE html><html><head><title>$name</title>$STYLE</head>
<body><h2>$name</h2><p id="out">Edit /apps/$name/index.html to build your app.</p>
<script>console.log("$name started");</script></body></html>"""

    val all: Map<String, String> = mapOf(
        "calculator" to """<!DOCTYPE html><html><head><title>Calculator</title>$STYLE</head><body>
<h2>Calculator</h2><input id="e" placeholder="2+2*3"><button onclick="c()">=</button><h1 id="r"></h1>
<script>function c(){try{document.getElementById('r').textContent=Function('return ('+document.getElementById('e').value+')')()}catch(x){document.getElementById('r').textContent='Error'}}</script>
</body></html>""",
        "todo" to """<!DOCTYPE html><html><head><title>Todo</title>$STYLE</head><body>
<h2>Todo</h2><input id="t" placeholder="New task"><button onclick="add()">Add</button><ul id="l"></ul>
<script>let items=JSON.parse(localStorage.getItem('todo')||'[]');
function draw(){l.innerHTML='';items.forEach((x,i)=>{let li=document.createElement('li');li.textContent=x+' ';let b=document.createElement('button');b.textContent='✓';b.onclick=()=>{items.splice(i,1);save()};li.appendChild(b);l.appendChild(li)})}
function save(){localStorage.setItem('todo',JSON.stringify(items));draw()}
function add(){if(t.value){items.push(t.value);t.value='';save()}}draw();</script></body></html>""",
        "clock" to """<!DOCTYPE html><html><head><title>Clock</title>$STYLE</head><body style="text-align:center">
<h1 id="c" style="font-size:64px;margin-top:30vh"></h1>
<script>setInterval(()=>c.textContent=new Date().toLocaleTimeString(),500)</script></body></html>""",
        "paint" to """<!DOCTYPE html><html><head><title>Paint</title>$STYLE</head><body>
<canvas id="cv" style="background:#fff;width:100%;height:70vh;touch-action:none"></canvas><br>
<button onclick="ctx.clearRect(0,0,cv.width,cv.height)">Clear</button>
<script>const cv=document.getElementById('cv');cv.width=cv.clientWidth;cv.height=cv.clientHeight;const ctx=cv.getContext('2d');ctx.lineWidth=4;ctx.strokeStyle='#d97757';let d=false;
cv.onpointerdown=e=>{d=true;ctx.beginPath();ctx.moveTo(e.offsetX,e.offsetY)};cv.onpointermove=e=>{if(d){ctx.lineTo(e.offsetX,e.offsetY);ctx.stroke()}};cv.onpointerup=()=>d=false;</script></body></html>""",
        "notes" to """<!DOCTYPE html><html><head><title>Notes</title>$STYLE</head><body>
<h2>Notes</h2><textarea id="n" style="width:100%;height:70vh;background:#2b2a27;color:#fff;font-size:16px"></textarea>
<script>n.value=localStorage.getItem('notes')||'';n.oninput=()=>localStorage.setItem('notes',n.value)</script></body></html>""",
    )
}
