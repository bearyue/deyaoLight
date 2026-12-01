const sceneData = [
  ['gold-dragon','金龙','#D7D129',[213,199,45]],['green-skin','绿皮','#C8D181',[185,196,126]],
  ['koi','锦鲤','#E8ABB4',[215,160,161]],['red-dragon','红龙','#F1A06B',[229,155,97]],
  ['goldfish','金鱼','#F3C759',[219,181,69]],['parrot','鹦鹉','#C88C46',[200,140,70]],
  ['thunder','雷龙','#B8D876',[181,205,123]],['aquatic-plants','水草','#8BD6A8',[135,198,162]],
  ['seawater','海水','#5DABF5',[75,154,209]],['sunset','日落','#D66D48',[188,103,62]],
  ['stream','溪流','#F5D46A',[215,189,89]],['manual','手动','#E6EBF2',null]
];
const icon=name=>`<span class="icon" style="--icon:url('../assets/icons/svg/${name}.svg')" aria-hidden="true"></span>`;
const fmt=n=>String(n).padStart(2,'0');
const toHex=rgb=>'#'+rgb.map(v=>fmt(Math.max(0,Math.min(255,v)).toString(16)).slice(-2)).join('').toUpperCase();
function mount(root,initialOnline){
 const state={online:initialOnline,lightOn:true,brightness:10,scene:'parrot',rgb:initialOnline?[200,140,70]:[200,176,67],timer:initialOnline,start:initialOnline?'18:00':'00:00',end:initialOnline?'23:00':'00:00'};
 const template=`<div class="view">
 <div class="statusbar"><span>23:48</span><span class="right-status">⌁ 5G ▥ ▥ ◯ 67%</span></div>
 <div class="nav"><button class="circle-btn back" aria-label="返回">${icon('arrow-left')}</button><div class="pill">${icon('link')}<span class="status-text">已连接</span></div><button class="circle-btn menu-trigger" aria-label="更多选项">${icon('more')}</button></div>
 <div class="section timer-section"><div class="timer-line"><div class="title" style="padding:0"><span>${icon('timer')} 定时</span></div><button class="switch" aria-label="切换定时" aria-pressed="false"></button></div><div class="timer-fields"><label>开灯 <input type="time" class="time-start" value="00:00"></label><span class="arrow">→</span><label>关灯 <input type="time" class="time-end" value="00:00"></label></div></div>
 <div class="section custom"><div class="title"><span>${icon('droplet')} 颜色</span></div><div class="ring-row">${['R','G','B'].map((ch,i)=>`<div class="ring-col" style="--channel:${['#ff3856','#00b83d','#0878ff'][i]}"><div class="dial" role="slider" tabindex="0" aria-label="${ch}颜色通道" aria-valuemin="0" aria-valuemax="255" data-channel="${i}"><svg viewBox="0 0 64 64" aria-hidden="true"><circle class="ring-track" cx="32" cy="32" r="27"/><circle class="ring-fill" cx="32" cy="32" r="27" pathLength="255" transform="rotate(-90 32 32)"/></svg><output class="rgb-value" data-channel="${i}"></output></div><b>${ch}</b></div>`).join('')}<div class="swatch-value"><i></i><span>#C88C46</span></div></div></div>
 <div class="section scenes-section"><div class="title"><span>${icon('grid')} 场景模式</span></div><div class="scenes"></div></div>
 <div class="section bright"><div class="title"><span>${icon('sun')} 亮度</span><span><span class="brightness-number">10</span>档</span></div><input class="range brightness-range" type="range" aria-label="亮度档位" min="1" max="10" step="1" value="10"></div></div>
 <div class="bottom"><button class="small refresh" aria-label="刷新连接">${icon('refresh')}</button><button class="action">${icon('power')}<span class="action-label">关闭灯光</span></button><button class="small menu-trigger" aria-label="更多选项">${icon('more')}</button></div>
 <div class="toast" role="status" aria-live="polite"></div><div class="modal"><div class="sheet"><h2>设备操作</h2><button class="try-connect">重新连接 / 刷新状态</button><button class="disconnect">模拟断开连接</button><button class="cancel">取消</button></div></div>`;
 root.innerHTML=template;
 const q=s=>root.querySelector(s),qa=s=>Array.from(root.querySelectorAll(s));
 const scenes=q('.scenes');
 sceneData.forEach(([id,label])=>{const btn=document.createElement('button');btn.className='scene';btn.dataset.id=id;btn.innerHTML=`<img src="../assets/scenes/svg/${id}.svg" alt=""><span>${label}</span>`;btn.setAttribute('aria-label',`切换场景：${label}`);btn.addEventListener('click',()=>{if(!state.online)return;state.scene=id;const info=sceneData.find(x=>x[0]===id);if(info[3])state.rgb=[...info[3]];render();toast(id==='manual'?'已进入手动调色':'已切换到'+label)});scenes.appendChild(btn)});
 let toastTimer;
 function toast(msg){const t=q('.toast');t.textContent=msg;t.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.classList.remove('show'),1700)}
 function setRange(el,value,max,color){const pct=(value-(el.min*1))/((el.max*1)-(el.min*1))*100;el.style.background=`linear-gradient(to right,${color} 0 ${pct}%,#D5DDE8 ${pct}% 100%)`}
 function render(){
  root.classList.toggle('online',state.online);root.classList.toggle('offline',!state.online);
  q('.status-text').textContent=state.online?'已连接':'未连接';
  q('.pill .icon').style.setProperty('--icon',`url('../assets/icons/svg/${state.online?'link':'wifi-off'}.svg')`);
  q('.brightness-number').textContent=state.brightness;
  q('.brightness-range').value=state.brightness;
  setRange(q('.brightness-range'),state.brightness,10,state.online?'#F59A2D':'#9BB3D0');
  q('.brightness-range').disabled=!state.online;
  qa('.scene').forEach(btn=>{btn.disabled=!state.online;btn.classList.toggle('is-selected',state.online&&btn.dataset.id===state.scene);btn.setAttribute('aria-pressed',String(state.online&&btn.dataset.id===state.scene))});
  const hex=toHex(state.rgb);q('.swatch-value i').style.background=hex;q('.swatch-value span').textContent=hex;
  qa('.dial').forEach(d=>{const v=state.rgb[+d.dataset.channel];d.querySelector('.ring-fill').style.strokeDasharray=`${v} 255`;d.setAttribute('aria-valuenow',v);d.setAttribute('aria-disabled',String(!state.online));d.tabIndex=state.online?0:-1});
  qa('output.rgb-value').forEach(o=>o.textContent=state.rgb[+o.dataset.channel]);
  q('.switch').disabled=!state.online;q('.switch').classList.toggle('on',state.timer);q('.switch').setAttribute('aria-pressed',String(state.timer));
  q('.time-start').disabled=!state.online||!state.timer;q('.time-end').disabled=!state.online||!state.timer;
  q('.time-start').value=state.start;q('.time-end').value=state.end;
  q('.action-label').textContent=!state.online?'重新连接':state.lightOn?'关闭灯光':'打开灯光';
  q('.action .icon').style.setProperty('--icon',`url('../assets/icons/svg/${state.online?'power':'refresh'}.svg')`);
 }
 function connect(){if(state.online){toast('设备状态已刷新（演示）');return;}q('.action-label').textContent='连接中…';setTimeout(()=>{state.online=true;state.rgb=[200,140,70];render();toast('模拟连接成功')},420)}
 function power(){if(!state.online){connect();return;}state.lightOn=!state.lightOn;render();toast(state.lightOn?'灯光已开启':'灯光已关闭')}
 q('.action').addEventListener('click',power);q('.refresh').addEventListener('click',connect);
 q('.brightness-range').addEventListener('input',e=>{if(!state.online)return;state.brightness=+e.target.value;render()});
 qa('.dial').forEach(d=>{const c=+d.dataset.channel;const change=v=>{if(!state.online)return;state.scene='manual';state.rgb[c]=Math.max(0,Math.min(255,Math.round(v)));render()};const point=e=>{const r=d.getBoundingClientRect();const angle=(Math.atan2(e.clientX-r.left-r.width/2,-(e.clientY-r.top-r.height/2))*180/Math.PI+360)%360;change(angle/360*255)};d.addEventListener('pointerdown',e=>{if(!state.online)return;d.setPointerCapture(e.pointerId);point(e)});d.addEventListener('pointermove',e=>{if(d.hasPointerCapture(e.pointerId))point(e)});d.addEventListener('keydown',e=>{const delta={ArrowRight:1,ArrowUp:1,ArrowLeft:-1,ArrowDown:-1,PageUp:10,PageDown:-10}[e.key];if(delta!==undefined||['Home','End'].includes(e.key)){e.preventDefault();change(e.key==='Home'?0:e.key==='End'?255:state.rgb[c]+delta)}});d.addEventListener('dblclick',()=>{if(!state.online)return;const n=prompt('输入 '+['R','G','B'][c]+' (0–255)',state.rgb[c]);if(n!==null&&n.trim()!==''&&Number.isFinite(+n))change(+n)})});
 q('.switch').addEventListener('click',()=>{if(!state.online)return;state.timer=!state.timer;render();toast(state.timer?'定时已开启':'定时已关闭')});
 q('.time-start').addEventListener('input',e=>{state.start=e.target.value});q('.time-end').addEventListener('input',e=>{state.end=e.target.value});
 const menu=show=>q('.modal').classList.toggle('show',show);
 qa('.menu-trigger').forEach(b=>b.addEventListener('click',()=>menu(true)));
 q('.cancel').addEventListener('click',()=>menu(false));q('.modal').addEventListener('click',e=>{if(e.target===q('.modal'))menu(false)});
 q('.try-connect').addEventListener('click',()=>{menu(false);connect()});
 q('.disconnect').addEventListener('click',()=>{state.online=false;render();menu(false);toast('已切换到未连接状态')});
 q('.back').addEventListener('click',()=>toast('演示页面：未设置上级导航'));
 render();
 return {getState:()=>({...state})};
}
mount(document.querySelector('#offline'),false);
mount(document.querySelector('#online'),true);
