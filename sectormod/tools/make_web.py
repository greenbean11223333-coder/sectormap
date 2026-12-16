#!/usr/bin/env python3
"""Builds web/index.html (the map page for the game server) from the Claude-hosted page source."""
import sys
src = sys.argv[1]; out = sys.argv[2]
s = open(src).read()
def rep(a, b, cnt=1):
    global s
    assert s.count(a) == cnt, (s.count(a), a[:70])
    s = s.replace(a, b)

rep('<claude-share></claude-share>', '<span id="lnk" class="sub" style="margin:0 0 0 8px">Connecting...</span>')
rep('<title>Earth Sector Control Map</title>', '<title>Earth Sector Control Map (game server)</title>')

# ---- styles ----
rep('.warn{color:#b3541e;font-size:.8rem;min-height:1em}', '''.warn{color:#b3541e;font-size:.8rem;min-height:1em}
#pl{position:absolute;inset:0;pointer-events:none;z-index:5}
.pd{position:absolute;width:12px;height:12px;margin:-6px 0 0 -6px;border-radius:50%;border:2px solid #fff;box-shadow:0 0 0 1px #000,0 1px 4px rgba(0,0,0,.6);background:#888}
.pd::after{content:attr(data-n);position:absolute;left:14px;top:-3px;font:600 11px/1 system-ui,sans-serif;color:#fff;background:rgba(0,0,0,.7);padding:2px 4px;border-radius:3px;white-space:nowrap}
.pd.cp{animation:pdp 1s ease-in-out infinite}
.pd.dead{opacity:.45}
@keyframes pdp{0%,100%{box-shadow:0 0 0 1px #000,0 0 0 3px #e53935}50%{box-shadow:0 0 0 1px #000,0 0 0 8px rgba(229,57,53,.2)}}
@media (prefers-reduced-motion:reduce){.pd.cp{animation:none}}
.nosec .c{border-color:transparent!important;background:transparent!important;outline-color:transparent}
.nosec .c.sel{outline:3px solid #ffd400}
.nosec .c::before,.nosec .c::after{display:none!important}
.plrow{display:flex;align-items:center;gap:6px;font-size:.85rem;padding:3px 0}''')

# ---- toolbar: toggles ----
rep('     <span class="sub" style="margin:0">Find</span>',
    '''     <label title="Show or hide the sector grid and its colors"><input id="secs" type="checkbox" checked> Sectors</label>
     <span class="sub" style="margin:0">Find</span>''')
rep('<div id="map"><div id="pin"></div><div id="bg"></div></div>', '<div id="map"><div id="pin"></div><div id="bg"></div></div>')

# ---- sidebar card with online players ----
rep('<div class="card"><h2>Active captures</h2><div id="act" class="act"></div></div>',
    '''<div class="card"><h2>Active captures</h2><div id="act" class="act"></div></div>
  <div class="card"><h2>In the game</h2><div class="sub"> <b>/sector</b> shows your sector, <b>/sector join &lt;team&gt;</b> picks your team, <b>/sector capture</b> starts a 20 minute capture of the enemy sector you stand in.</div></div>''')

# ---- enemy captures start in game ----
rep('''    if(e.active)return warn("This sector is already being captured.");
    {const m=limitMsg(tid);if(m)return warn(m)}
    const w=warOf(tid,e.team);''', '''    if(e.active)return warn("This sector is already being captured.");
    if(!isOwner)return warn("Enemy captures start in the game. Stand inside the sector and type /sector capture.");
    {const m=limitMsg(tid);if(m)return warn(m)}
    const w=warOf(tid,e.team);''')
rep('$("cap").textContent=(t&&e.team!==tid)?"Start 20 min capture":"Capture";',
    '$("cap").textContent=(t&&e.team!==tid)?(isOwner?"Start 20 min capture (admin)":"Capture in game: /sector capture"):"Capture";')
rep('Your team must be at war with the sector\'s owner (see War below). Press Start 20 min capture. The sector turns grey and a live timer counts down on it for everyone.',
    'Your team must be at war with the sector\'s owner (see War below). In the game, stand inside the enemy sector and type /sector capture. The sector turns grey, a boss bar and a particle border show in game, and a live timer counts down on the map for everyone.')
rep('<li>Each team can run only one enemy capture at a time.</li>', '''<li>Each team can run only one enemy capture at a time.</li>
    <li>You have to stay inside the sector for the whole 20 minutes. If you leave it, die, leave the overworld or log out, the capture is aborted and your team gets the 90 minute cooldown.</li>''')
rep('<h3>Capturing an unclaimed sector</h3>', '''<h3>In the game</h3>
   <ul>
    <li>/sector shows the sector you are standing in, its owner and any capture.</li>
    <li>/sector join &lt;team&gt; picks your team (or put yourself on a vanilla scoreboard team with the same name). /sector leave undoes it.</li>
    <li>/sector claim claims an unclaimed sector, /sector capture captures an enemy sector, /sector abort stops the capture in the sector you stand in.</li>
    <li>Everything that shows in the Global news is also announced in game chat.</li>
   </ul>
   <h3>Capturing an unclaimed sector</h3>''')

# ---- JS: shim in front of the main script ----
shim = r'''<script>
// Connects the page to the game server instead of Claude: same db calls, backed by /api on this server.
(function(){
  const S={v:0,docs:{},subs:[],ready:false,ok:false};
  let token="";
  try{const q=new URLSearchParams(location.search).get("admin");if(q){localStorage.setItem("sm_token",q);history.replaceState(null,"",location.pathname)}token=localStorage.getItem("sm_token")||""}catch(e){}
  const clone=o=>o===undefined?undefined:JSON.parse(JSON.stringify(o));
  const snapDoc=p=>({exists:Object.prototype.hasOwnProperty.call(S.docs,p),id:p.split("/").pop(),data:()=>clone(S.docs[p])});
  const snapCol=c=>({docs:Object.keys(S.docs).filter(p=>p.startsWith(c+"/")&&p.indexOf("/",c.length+1)<0).map(snapDoc)});
  const sigDoc=p=>JSON.stringify(S.docs[p]===undefined?null:S.docs[p]);
  const sigCol=c=>JSON.stringify(Object.keys(S.docs).filter(p=>p.startsWith(c+"/")&&p.indexOf("/",c.length+1)<0).map(p=>[p,S.docs[p]]));
  function fire(){S.subs.forEach(s=>{const g=s.sig();if(g!==s.last){s.last=g;try{s.cb(s.snap())}catch(e){console.error(e)}}})}
  function setStatus(ok){S.ok=ok;const el=document.getElementById("lnk");if(el){el.textContent=ok?"Live: connected to the game server":"Offline: can't reach the game server";el.style.color=ok?"#2e7d32":"#b3382c"}}
  async function sync(){
    try{
      const r=await fetch("api/state?v="+S.v,{cache:"no-store"});if(!r.ok)throw 0;const j=await r.json();
      if(j.docs){S.docs=j.docs;S.v=j.v;S.ready=true;fire()}else if(j.v!==undefined&&!S.ready){S.ready=true}
      setStatus(true);
    }catch(e){setStatus(false)}
  }
  let q=Promise.resolve();
  function send(ops){
    q=q.then(async()=>{
      const r=await fetch("api/write",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({ops,token})});
      if(!r.ok){await sync();throw new Error("write refused")}
      await sync();
    });
    return q.catch(e=>{throw e});
  }
  const api={
    doc:p=>({
      get:async()=>snapDoc(p),
      set:v=>{S.docs[p]=clone(v);fire();return send([{op:"set",path:p,data:clone(v)}])},
      delete:()=>{delete S.docs[p];fire();return send([{op:"delete",path:p}])},
      onSnapshot:cb=>{const s={cb,sig:()=>sigDoc(p),snap:()=>snapDoc(p),last:null};s.last=s.sig();S.subs.push(s);setTimeout(()=>cb(s.snap()),0)}
    }),
    collection:c=>({
      get:async()=>snapCol(c),
      onSnapshot:cb=>{const s={cb,sig:()=>sigCol(c),snap:()=>snapCol(c),last:null};s.last=s.sig();S.subs.push(s);setTimeout(()=>cb(s.snap()),0)}
    })
  };
  window.claude={use:async name=>{
    if(name==="db"){
      for(let i=0;i<40&&!S.ready;i++){await sync();if(S.ready)break;await new Promise(r=>setTimeout(r,250))}
      return api;
    }
    if(name==="user"){
      let owner=false;
      try{if(token){const r=await fetch("api/whoami?token="+encodeURIComponent(token));owner=!!(await r.json()).owner}}catch(e){}
      return {isOwner:async()=>owner};
    }
    return null;
  }};
  sync();setInterval(sync,1000);
  window.__smState=S;
})();
</script>
<script>
const $=id=>document.getElementById(id);'''
rep('<script>\nconst $=id=>document.getElementById(id);', shim)

# ---- JS: players + sectors toggle (before the sound section) ----
players_js = r'''
// ---- Sectors toggle ----
$("secs").checked=store.get("sm_secs")!=="off";
const applySecs=()=>map.classList.toggle("nosec",!$("secs").checked);
$("secs").onchange=()=>{store.set("sm_secs",$("secs").checked?"on":"off");applySecs()};applySecs();
'''
rep('// ---- sound effects (made in the browser, no files) ----', players_js + '\n// ---- sound effects (made in the browser, no files) ----')
# team list changes should recolor dots
rep('  renderActive();showInfo();\n}\nfunction applyAdmin', '  renderActive();showInfo();if(typeof plDraw==="function")plDraw();\n}\nfunction applyAdmin')

# ---- capital timers run on the game server now (Rules.capitalTick), so the page no longer runs them ----
rep('setInterval(capTick,5000);', '// capital timers are run by the game server')
rep('      setTimeout(capTick,300)}', '      }')
# ---- only the attacking team (or the admin) can abort; defenders must stop it in the game ----
rep("""  if(!s||!s.cap||Date.now()>=s.cap.end)return;
  try{""", """  if(!s||!s.cap||Date.now()>=s.cap.end)return;
  if(!isOwner&&$("myteam").value!==s.cap.team)return warn("Only the attacking team can abort. To stop it, kill the attacker or push them out of the sector in the game.");
  try{""")
rep('<li>Any team can press Abort capture on a sector that is being captured.</li>',
    '<li>Only the attacking team (or the admin) can press Abort capture. Defenders stop a capture in the game by killing the attacker or pushing them out of the sector.</li>')
rep('/sector abort stops the capture in the sector you stand in.', "/sector abort calls off your own team's capture in the sector you stand in.")
open(out, 'w').write(s)
print("ok", len(s))
