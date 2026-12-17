'use strict';
const $=s=>document.querySelector(s), main=$('main'), nav=$('nav');
const paths={
 back:'M15 5l-7 7 7 7 M8 12h13',
 gear:'M9 3l1-2h4l1 2 2 1 2-1 3 4-2 2v5l2 2-3 4-2-1-2 1-1 3h-4l-1-3-2-1-2 1-3-4 2-2V9L2 7l3-4 2 1z M16 12a4 4 0 1 1-8 0 0 1 1 8 0',
 code:'M7 7l-5 5 5 5 M17 7l5 5-5 5 M14 4l-4 16',
 desktop:'M2 4h20v13H2z M12 17v4 M7 21h10',
 route:'M5 6v12M5 12c10 0 5-6 14-6M5 12c10 0 5 6 14 6 M16 3l3 3-3 3 M16 15l3 3-3 3',
 shield:'M12 2l9 4v6q-1 7-9 10-8-3-9-10V6z M8 12l3 3 5-6',
 terminal:'M3 5h18v14H3z M7 9l3 3-3 3 M13 15h4',
 home:'M3 10 12 3l9 7v10H3z M9 20v-7h6v7',
 chat:'M4 4h16v13H9l-5 4z M8 9h8 M8 13h5',
 camera:'M3 7h4l2-3h6l2 3h4v13H3z M16 13a4 4 0 1 1-8 0 0 1 1 8 0',
 files:'M2 5h8l2 3h10v12H2z M3 11h18',
 apps:'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
 link:'M9 15l6-6 M7 12l-2 2a4 4 0 0 0 6 6l3-3 M17 12l2-2a4 4 0 0 0-6-6l-3 3',
 tasks:'M2 12h5l3-8 4 16 3-8h5',
 doc:'M5 2h9l5 5v15H5z M14 2v6h5 M8 12h8 M8 16h6',
 refresh:'M20 11a8 8 0 1 0-2 6 M20 4v7h-7',
 play:'M6 4l14 8-14 8z', stop:'M5 5h14v14H5z'
};
const svg=k=>'<svg aria-hidden="true" viewBox="0 0 24 24"><path d="'+paths[k]+'"/></svg>';
function el(tag,parent,text='',cls=''){
 const e=document.createElement(tag);e.className=cls;e.textContent=text;parent.appendChild(e);return e;
}
function btn(parent,text,act,cls='',icon){
 const b=el('button',parent,text,cls);if(icon)b.insertAdjacentHTML('afterbegin',svg(icon));
 b.onclick=act;return b;
}
let timeout,seq=0,callbacks=new Map(),screen='home',rev=0,path=[],attachment='',historyLog=[],busy=false,draft='';
function note(text){clearTimeout(timeout);$('aside').textContent=text;$('aside').hidden=false;timeout=setTimeout(()=>$('aside').hidden=true,4000)}
function confirmAction(title,msg,yes){
 const d=$('dialog');$('dialog h2').textContent=title;$('dialog p').textContent=msg;
 $('#no').onclick=()=>d.close();$('#yes').onclick=()=>{d.close();yes()};d.showModal();
}
function request(action,data={}){
 return new Promise(resolve=>{callbacks.set(++seq,resolve);Phone.call(seq,JSON.stringify({action,...data}))});
}
function reply(id,json){if(callbacks.has(id)){const value=JSON.parse(json);callbacks.get(id)(value);callbacks.delete(id);if(value.error&&!value.connection)note(value.error)}}
const tabs=['home','chat','camera','files','apps'];
tabs.forEach((key,i)=>{
 const b=btn(nav,['Главная','ИИ-чат','','Файлы','Приложения'][i],()=>key==='camera'?request('camera'):go(key),i===2?'cam':'',key);
 if(i===2)b.setAttribute('aria-label','Сканировать документ');
});
let timer=0,thread=Date.now(),unlocked=false,trail=[],sortKey='ram',reverse=false,mutating=false;
const nameMap={home:'My Fedora',terminal:'Терминал',laptopCamera:'Камера Фёдора',tasks:'Диспетчер задач',apps:'Приложения',archive:'Мои сканы',chat:'ИИ-чат',files:'Файлы',fileview:'Просмотр',filemove:'Переместить',settings:'Настройки',threads:'История чатов'};
function lockUI(){stopLaptopCamera();closeTerminal();iconCache.clear();iconChecked.clear();unlocked=false;rev++;clearTimeout(timer);main.replaceChildren();if($('dialog').open)$('dialog').close()}
let sshState='connecting';
function connectedToFedora(){return sshState==='online'||sshState==='relayed'}
const connectionLabels={
 connecting:'Подключаемся к Фёдору…',online:'Фёдор в сети',relayed:'Фёдор в сети через VPS',offline:'Фёдор недоступен. Повторяем автоматически.',
 credentials:'Пароль SSH изменился или вход отклонён. Проверь настройки.',
 hostkey:'Отпечаток SSH изменился. Проверь его на Фёдоре.'
};
function paintConnection(){
 for(const label of document.querySelectorAll('[data-connection]')){
  label.textContent=connectionLabels[sshState]||connectionLabels.connecting;
  label.classList.toggle('good',connectedToFedora());
 }
}
function connectionBadge(parent){
 const label=el('small',parent,'','connection-status');
 label.dataset.connection='';paintConnection();return label;
}
function loggedIn(){
 unlocked=true;sshState=Phone.connectionStatus();const generation=++iconGeneration;
 iconCache.clear();iconChecked.clear();
 request('cachedIcons').then(r=>{
  if(!unlocked||iconGeneration!==generation||!r.icons)return;
  for(const [id,value] of Object.entries(r.icons))if(!iconCache.has(id))iconCache.set(id,value);
  redrawIcons();
 });
 go('home');
}
function connectionChanged(state){
 sshState=state;paintConnection();
 if(!unlocked||!connectedToFedora())return;
 if((screen==='files'||screen==='apps')&&main.querySelector('.waiting-remote'))go(screen);
 if(screen==='terminal'&&terminalSession?.waiting)terminalSession.retry();
}
function backPage(){
 if($('dialog').open)return $('dialog').close();
 if(screen==='fileview'){closeFilePreview();return}
 if(screen==='filemove'){go('files');return}
 if(screen==='files'&&fileSource){
  const parts=filePaths[fileSource];
  if(parts.length)fileForward[fileSource].push(parts.pop());else fileSource=null;
  return go('files');
 }
 if(screen==='home')return request('quit');
 go(({archive:'files',threads:'chat'})[screen]||'home');
}
$('#settings').innerHTML=svg('gear');$('#settings').onclick=()=>go('settings');
$('#back').textContent='Назад';$('#back').onclick=backPage;
function reset(key,title){
 stopLaptopCamera();closeTerminal();rev++;clearTimeout(timer);screen=key;main.dataset.page=key;main.replaceChildren();window.scrollTo(0,0);
 main.classList.remove('enter');void main.offsetWidth;main.classList.add('enter');
 [...nav.children].forEach((e,i)=>e.classList.toggle('on',tabs[i]===key||(key==='tasks'&&i===4)||(key==='archive'&&i===3)||(key==='threads'&&i===1)));
 $('header strong').textContent=title||nameMap[key];
 const fullFile=key==='fileview'||key==='filemove';
 const isTerminal=key==='terminal';
 nav.hidden=isTerminal||fullFile;
 $('header').hidden=fullFile;
 const back=$('#back');
 back.hidden=['home','chat','apps'].includes(key)||key==='files';
 if(isTerminal)back.innerHTML=svg('back');else back.textContent='Назад';
 $('#settings').hidden=key!=='home';

 $('header').classList.toggle('root',key==='home');return rev;
}
function item(parent,name,desc,icon){
 const row=el('div',parent,'','item');row.insertAdjacentHTML('afterbegin',svg(icon));
 const box=el('div',row);el('b',box,name);el('small',box,desc);return row;
}
async function settings(){
 const id=rev,p=await request('profile');if(rev!==id)return;
 el('h2',main,'Подключение');
 item(main,'Фёдор','SSH · порт 22','link');
 btn(main,'Изменить подключение',()=>request('configure'),'wide');
 el('h2',main,'Доступ извне');
 item(main,'Туннель через VPS',p.relay?'Основной маршрут к Фёдору':'Настраивается при первом подключении в домашней сети','link');
 if(p.relay)btn(main,'Отключить туннель',async()=>{await request('disableRelay');go('settings')},'wide');
 else btn(main,'Включить туннель',async()=>{const result=await request('enableRelay');if(result.saved)go('settings')},'wide primary','link');
 el('h2',main,'Безопасность');
 item(main,'Биометрия',p.bio?'Включена':'Включи при настройке SSH','shield');
 if(p.bio)btn(main,'Отключить биометрию',()=>confirmAction('Отключить быстрый вход?','При следующем входе потребуется пароль My Fedora.',async()=>{await request('forgetBio');go('settings')}),'wide');
 if(!p.bio)btn(main,'Включить вход по отпечатку',()=>request('enableBio'),'wide','shield');
 el('h2',main,'На телефоне');
 btn(main,'История чатов',()=>go('threads'),'wide','chat');
 btn(main,'Архив сканов',()=>go('archive'),'wide','doc');
 btn(main,'Выйти и заблокировать',()=>request('logout'),'wide stop');
 el('small',main,'My Fedora  ·  0.5.3');
}
async function saveCopy(bucket,data){
 const r=await request('save',{bucket,...data});
 if(r.saved)note('Сохранено в My Fedora/'+r.saved);
}
const iconCache=new Map(),iconChecked=new Set();
let iconGeneration=0;
function redrawIcons(){
 for(const row of main.querySelectorAll('[data-app]'))renderIcon(row);
}
async function iconsFor(data){
 const generation=iconGeneration;
 const missing=data.map(a=>a.id).filter(id=>!iconChecked.has(id));
 for(const id of missing)iconChecked.add(id);
 for(let start=0;start<missing.length;start+=100){
  const batch=missing.slice(start,start+100);
  const res=await request('icons',{ids:batch});
  if(!unlocked||generation!==iconGeneration)return;
  if(!res.icons){for(const id of batch)iconChecked.delete(id);continue}
  for(const [id,value] of Object.entries(res.icons))iconCache.set(id,value);
  redrawIcons();
 }
}
function pruneIcons(data){
 const ids=new Set(data.map(app=>app.id));
 for(const id of iconCache.keys())if(!ids.has(id)){iconCache.delete(id);iconChecked.delete(id)}
}
function renderIcon(row){
 const data=iconCache.get(row.dataset.app);
 if(!data)return;
 const existing=row.firstElementChild;
 const url='data:image/png;base64,'+data;
 if(existing.tagName==='IMG'){if(existing.getAttribute('src')!==url)existing.src=url;return}
 const img=new Image();img.alt='';img.className='appIcon';img.src=url;
 existing.replaceWith(img);
}
function launch(parent,a){
 if(!a)return;
 const row=item(parent,a.name,a.active?'Работает':'',({OpenCode:'code',RustDesk:'desktop',OmniRoute:'route'})[a.id]||'apps');
 row.dataset.app=a.id;row.classList.add('application');renderIcon(row);
 const change=async()=>{
   if(mutating)return;
   mutating=true;b.disabled=true;b.textContent=a.active?'Закрытие…':'Запуск…';
   const r=await request(a.active?'stop':'start',{id:a.id,refs:a.refs,internal:a.internal,own:a.own});
   mutating=false;
   if(!r.error){
     Object.assign(a,r);
     const tmp=document.createElement('div');launch(tmp,a);row.replaceWith(tmp.firstChild);
     note(r.active?(b.classList.contains('stop')?'Окно ещё открыто. Проверь запрос сохранения на ноутбуке.':'Приложение запущено'):(b.classList.contains('stop')?'Приложение закрыто':'Пока не удалось подтвердить запуск'));
   }else{b.disabled=false;b.textContent='Повторить'}
 };
 const b=btn(row,a.active?'Стоп':'Запуск',()=>a.active?confirmAction('Закрыть '+a.name+'?','Могут закрыться все окна приложения. Сохрани изменения на ноутбуке.',change):change(),a.active?'stop':'start');
 b.setAttribute('aria-label',(a.active?'Закрыть ':'Запустить ')+a.name);
}
function filterList(data,paint){
 const f=el('input',main);f.placeholder=screen==='apps'?'Поиск приложений':'Поиск по названию';f.type='search';
 const list=el('div',main,'','catalog');
 f.oninput=()=>{list.replaceChildren();let matches=data.filter(a=>a.name.toLowerCase().includes(f.value.toLowerCase()));
 if(!matches.length)el('p',list,'Ничего не найдено');matches.forEach(a=>paint(list,a))};f.oninput();return f;
}
async function catalog(data,current){
 pruneIcons(data);
 const sorted=arr=>arr.sort((a,b)=>Number(b.active)-Number(a.active)||a.name.localeCompare(b.name,'ru'));
 const f=filterList(sorted(data),launch);
 iconsFor(data);
 async function refresh(){
  if(current!==rev||!unlocked)return;
  if(!document.hidden&&!mutating&&!$('dialog').open){
   const r=await request('apps');
   if(current!==rev||!unlocked||r.error)return;
   if(!mutating&&!$('dialog').open&&JSON.stringify(data)!==JSON.stringify(sorted(r.apps))){
    data.splice(0,data.length,...r.apps);pruneIcons(data);f.oninput();iconsFor(data);
   }
  }
  if(current===rev)timer=setTimeout(refresh,5000);
 }
 timer=setTimeout(refresh,5000);
}
function rate(n){
 if(n<1024)return Math.round(n)+' Б/с';
 if(n<1048576)return Math.round(n/1024)+' КБ/с';
 return (n/1048576).toFixed(1)+' МБ/с';
}
function graph(parent,k,title){
 const box=el('div',parent,'','chart '+k);el('small',box,title);el('b',box,'—');
 box.setAttribute('role','button');box.tabIndex=0;box.setAttribute('aria-expanded','false');
 const toggle=()=>{
  const expand=!box.classList.contains('expanded');
  for(const other of parent.children){
   other.classList.remove('expanded');other.setAttribute('aria-expanded','false');
  }
  if(expand){
   box.classList.add('expanded');box.setAttribute('aria-expanded','true');
   box.scrollIntoView({block:'nearest',behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'});
  }
 };
 box.onclick=toggle;
 box.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();toggle()}};

 const chart=document.createElementNS('http://www.w3.org/2000/svg','svg');
 chart.setAttribute('viewBox','0 0 200 68');chart.setAttribute('preserveAspectRatio','none');
 chart.innerHTML='<path class="grid" d="M0 17H200 M0 34H200 M0 51H200 M40 0V68 M80 0V68 M120 0V68 M160 0V68"/><path class="area"/><path class="line"/><path class="second"/>';box.appendChild(chart);
 el('small',box,'','detail');
}
function update(r){
 const now=Date.now();
 if(trail.length&&now-trail[trail.length-1].time>30000)trail=[];
 trail.push({...r,time:now});trail=trail.filter(x=>now-x.time<60000);
 const details={gpu:Number.isFinite(r.gpu)?'Графические процессы пользователя':'Данные GPU недоступны',cpu:r.count+' процессов',ram:(r.ram*r.total/100).toFixed(1)+' из '+r.total+' ГБ',disk:'Чтение '+rate(r.read)+' · Запись '+rate(r.write),rx:'Отправка '+rate(r.tx)};
 for(const k of ['cpu','gpu','ram','disk','rx']){
  const box=$('.chart.'+k);if(!box)continue;
  box.querySelector('b').textContent=k==='rx'?rate(r.rx):Number.isFinite(r[k])?r[k]+'%':'—';
  box.querySelector('.detail').textContent=details[k];
  const max=k==='rx'?Math.max(1024,...trail.map(t=>Math.max(t.rx,t.tx))):100;
  function series(key){
   const pts=trail.filter(a=>Number.isFinite(a[key])).map(a=>[200-(now-a.time)/300,66-64*Math.min(1,a[key]/max)]);
   if(!pts.length)return '';
   if(pts.length===1)pts.unshift([193,pts[0][1]]);
   return 'M'+pts.map(p=>p.join(',')).join(' L');
  }
  const line=series(k);
  box.querySelector('.line').setAttribute('d',line);
  box.querySelector('.area').setAttribute('d',line?line+' L200 68 L'+(trail.length===1?193:200-(now-trail[0].time)/300)+' 68 Z':'');
  if(k==='rx')box.querySelector('.second').setAttribute('d',series('tx'));
 }
 for(const ring of document.querySelectorAll('.ring')){
  const n=r[ring.dataset.key];ring.querySelector('b').textContent=n+'%';
  ring.querySelector('.value').style.strokeDashoffset=100-n;
 }
 $('.summary').textContent=screen==='home'?'↓ '+rate(r.rx)+'     ↑ '+rate(r.tx):'Последняя минута · Свободно '+r.free+' ГБ';
}
function monitor(){
 const card=el('section',main,'','monitor');
 const head=el('div',card,'','monitorTitle');el('b',head,screen==='home'?'Диспетчер задач':'Производительность');
 if(screen==='home'){
  card.tabIndex=0;card.setAttribute('role','button');card.onclick=()=>go('tasks');
  card.onkeydown=e=>{if(e.key==='Enter')go('tasks')};
  const gauges=el('div',card,'','rings');
  for(const [key,label] of [['cpu','CPU'],['ram','RAM'],['space','Диск занят']]){
   const part=el('div',gauges);const ring=el('div',part,'','ring '+key);ring.dataset.key=key;
   ring.innerHTML='<svg viewBox="0 0 80 80"><circle cx="40" cy="40" r="34"/><circle class="value" pathLength="100" cx="40" cy="40" r="34"/></svg>';
   el('b',ring,'—');el('small',part,label);
  }
 }else{
  const plots=el('div',card,'','plots');
  for(const [k,label] of [['cpu','Процессор'],['gpu','Видеокарта'],['ram','Память'],['disk','Активность диска'],['rx','Сеть · приём']])graph(plots,k,label);
 }
 el('small',card,'Собираем данные…','summary');
}
function taskTable(){
 const tools=el('div',main,'','tools');
 const input=el('input',tools);input.placeholder='Название или PID';input.type='search';
 const line=el('div',tools,'','cols labels'), list=el('div',main,'','processes');
 let records=[];
 function paint(){
   const q=input.value.trim().toLowerCase();list.replaceChildren();
   const hits=records.filter(p=>p.name.toLowerCase().includes(q)||String(p.pid).includes(q));
   hits.sort((a,b)=>(reverse?-1:1)*(sortKey==='name'?a.name.localeCompare(b.name):b[sortKey]-a[sortKey]));
   for(const a of hits){
     const row=el('div',list,'','cols proc'),name=el('div',row);el('b',name,a.name);el('small',name,'PID '+a.pid);
     for(const k of ['cpu','ram']){
       const cell=el('span',row,k==='ram'?Math.round(a.ram/1024):a.cpu+'%');
       cell.style.setProperty('--fill',Math.min(100,k==='ram'?a.ram/10240:a.cpu*2)+'%');
     }
     if(a.ref){
       const b=btn(row,'',()=>confirmAction('Завершить '+a.name+'?','PID '+a.pid+'. Несохранённые данные могут быть потеряны.',async()=>{
          const r=await request('terminate',{ref:a.ref});if(r.requested)note('Запрос на завершение отправлен');
       }),'end','stop');b.setAttribute('aria-label','Завершить '+a.name);
     }else el('small',row,'—');
   }
   if(!hits.length)el('p',list,'Нет совпадений');
 }
 for(const [k,label] of [['name','Имя'],['cpu','CPU'],['ram','RAM · МБ']]){
  const b=btn(line,label,()=>{reverse=k===sortKey?!reverse:false;sortKey=k;paint();mark()});b.dataset.key=k;b.dataset.label=label;
 }
 function mark(){for(const b of line.children)b.textContent=b.dataset.label+(sortKey===b.dataset.key?(reverse?' ↑':' ↓'):'')}
 mark();input.oninput=paint;return data=>{records=data;paint()};
}
async function watch(key,current){
 monitor();let services,paint;
 if(key==='home'){
  connectionBadge(main);
  const commandRow=el('div',main,'','row terminal-actions');
  btn(commandRow,'Терминал',()=>showTerminal(false),'primary','terminal');
  btn(commandRow,'OpenCode CLI',()=>showTerminal(true),'','code');
  btn(main,'Переключиться на VPS',()=>showTerminal(false,true),'wide','desktop');
  el('h2',main,'Быстрый запуск');services=el('div',main,'','services');
  const remoteControls=el('div',main,'','row');
  const connect=btn(remoteControls,'RustDesk',async()=>{
   connect.disabled=true;connect.textContent='Запускаем…';
   try{
    const r=await request('rustdesk_start');
    if(r.ticket&&current===rev)await request('rustdesk_open',{ticket:r.ticket});
   }finally{connect.disabled=false;connect.textContent='RustDesk'}
  },'','desktop');
  btn(remoteControls,'Камера Фёдора',()=>go('laptopCamera'),'','camera');
  const row=el('div',main,'','row');
  btn(row,'Мои сканы',()=>go('archive'),'','doc');btn(row,'Приложения',()=>go('apps'),'','apps');
 }else{
  const bar=el('div',main,'','monitorTitle');el('h2',bar,'Процессы');btn(bar,'Приложения',()=>go('apps'),'','apps');paint=taskTable();
 }
 async function tick(){
   if(current!==rev||!unlocked)return;
   if(!document.hidden&&!$('dialog').open&&!mutating){
     const r=await request(key);
     if(current!==rev||!unlocked)return;
     if(r.error){
       $('.summary').textContent=r.connection?(connectionLabels[sshState]||connectionLabels.connecting):'Данные временно недоступны';
       if(current===rev)timer=setTimeout(tick,2500);
       return;
     }
     update(r);
     if(!$('dialog').open&&!mutating){
       if(paint)paint(r.tasks);
       else if(services.dataset.state!==JSON.stringify(r.apps)){
         services.dataset.state=JSON.stringify(r.apps);services.replaceChildren();r.apps.forEach(a=>launch(services,a));iconsFor(r.apps);
       }
     }
   }
   if(current===rev)timer=setTimeout(tick,key==='tasks'?2100:4700);
 }
 return tick();
}
async function go(key){
 if(!unlocked)return;
 const current=reset(key);
 if(key==='settings')return settings();
 if(key==='laptopCamera')return showLaptopCamera(current);
 if(key==='chat')return chat();
 if(key==='archive')return archive(current);
 if(key==='threads'){
  const r=await request('threads');if(current!==rev||r.error)return;
  if(!r.list.length)el('p',main,'Сохранённые диалоги появятся здесь.');
  for(const t of r.list){
   const row=item(main,t.title,new Date(t.id).toLocaleString('ru-RU'),'chat');
   btn(row,'Открыть',async()=>{if(busy)return note('Дождись ответа');const m=await request('openThread',{id:t.id});if(current!==rev||m.error)return;historyLog=m.list;thread=t.id;draft='';attachment='';go('chat')});
  }return;
 }
 if(key==='home'||key==='tasks')return watch(key,current);
 if(key==='files')return filesScreen(current);
 if(key==='apps')btn(main,'Диспетчер задач',()=>go('tasks'),'wide primary','tasks');
 const wait=connectionBadge(main);wait.classList.add('waiting-remote');
 const r=await request(key,key==='files'?{path}:{});
 if(current!==rev)return;
 if(r.error){if(!r.connection){wait.remove();btn(main,'Повторить',()=>go(key),'wide')}return}
 wait.remove();
 if(key==='apps')return catalog(r.apps,current);
 btn(main,'Обновить',()=>go(key),'wide','refresh');
}
let fileSource=null;
const filePaths={device:[],jackson:[]},fileForward={device:[],jackson:[]};
const fileTitle=name=>name==='Screenshots'?'Мои скриншоты':name;
function refreshFiles(){if(unlocked&&screen==='files')go('files')}
function browse(source,parts=[]){
 fileSource=source;filePaths[source]=parts;fileForward[source]=[];go('files');
}
function fileRequest(action,source,parts,extra={}){
 return request(action,{local:source==='device',path:[...parts],...extra});
}
function fileSize(size){
 if(size>=1048576)return (size/1048576).toFixed(1)+' МБ';
 if(size>=1024)return Math.round(size/1024)+' КБ';
 return size+' Б';
}
function nameDialog(title,initial,accept){
 const dialog=$('dialog');$('dialog h2').textContent=title;$('dialog p').textContent='';
 const input=el('input',$('dialog p'));
 input.value=initial;input.placeholder='Имя';input.setAttribute('aria-label','Имя');
 $('#no').onclick=()=>dialog.close();
 $('#yes').onclick=()=>{const name=input.value.trim();if(!name)return;dialog.close();accept(name)};
 dialog.showModal();input.focus();input.select();
}
async function filesScreen(current){
 if(!fileSource){
  btn(main,'Каталог jackson',()=>browse('jackson'),'wide primary','files');
  btn(main,'Мои файлы',()=>browse('device'),'wide','doc');
  btn(main,'Мои скриншоты',()=>browse('device',['Screenshots']),'wide','desktop');
  btn(main,'Мои сканы',()=>go('archive'),'wide','camera');
  return;
 }
 const source=fileSource,parts=[...filePaths[source]];
 const bar=el('div',main,'','file-location');
 const up=btn(bar,'↑',backPage,'file-up');up.setAttribute('aria-label','На уровень выше');
 const down=btn(bar,'↓',()=>{filePaths[source].push(fileForward[source].pop());go('files')},'file-up');
 down.disabled=!fileForward[source].length;down.setAttribute('aria-label','Вернуться в открытую папку');
 el('b',bar,[source==='device'?'Мои файлы':'jackson',...parts.map(fileTitle)].join(' / '));
 const actions=el('div',main,'','row');
 if(source==='device')btn(actions,'Добавить файл',()=>request('importLocal',{screenshots:parts[0]==='Screenshots',path:parts}),'','doc');
 btn(actions,'Новая папка',()=>nameDialog('Новая папка','',async name=>{
  const r=await fileRequest('mkdir',source,parts,{name});if(r.created&&current===rev)go('files');
 }),'','files');
 const wait=source==='jackson'?connectionBadge(main):el('p',main,'Открываем папку…');
 wait.classList.add('waiting-remote');
 const r=await fileRequest('files',source,parts);
 if(current!==rev)return;
 if(r.error){
  if(!r.connection){wait.remove();btn(main,'Повторить',refreshFiles,'wide','refresh')}
  return;
 }
 wait.remove();
 if(!r.items.length){el('p',main,'Папка пуста');return}
 const entries=[...r.items].sort((a,b)=>Number(b.folder)-Number(a.folder));
 filterList(entries,(list,file)=>{
  const row=item(list,fileTitle(file.name),file.folder?'Папка':fileSize(file.bytes),file.folder?'files':'doc');
  const open=()=>file.folder?browse(source,[...parts,file.name]):openFile(source,parts,file.name);
  btn(row,'Открыть',open);
  if(!file.folder){
   const more=btn(row,'⋯',()=>fileActions(source,parts,file.name),'file-more');
   more.setAttribute('aria-label','Действия с файлом '+file.name);
  }
 });
}
function fileActions(source,parts,name){
 const current=rev;
 const dialog=$('dialog');
 $('dialog h2').textContent=name;
 const body=$('dialog p');body.replaceChildren();
 $('#yes').hidden=true;$('#no').textContent='Закрыть';
 dialog.addEventListener('close',()=>{$('#yes').hidden=false;$('#no').textContent='Отмена'},{once:true});
 const pick=operation=>{dialog.close();setTimeout(operation,0)};
 btn(body,'Переименовать',()=>pick(()=>nameDialog('Переименовать',name,async newName=>{
  if(newName===name)return;
  const r=await fileRequest('move_file',source,parts,{name,newName,destination:parts});
  if(r.moved&&current===rev)go('files');
 })),'wide');
 btn(body,'Переместить',()=>pick(()=>movePicker(source,parts,name,[])),'wide');
 if(source==='jackson')btn(body,'Открыть на Фёдоре',()=>pick(async()=>{
  const r=await fileRequest('open_file',source,parts,{name});
  if(r.opened)note('Открыто на Фёдоре');
 }),'wide');
 $('#no').onclick=()=>dialog.close();dialog.showModal();
}
async function movePicker(source,parts,name,destination){
 const current=reset('filemove');
 const actions=el('div',main,'','full-file-actions');
 btn(actions,'×',()=>go('files')).setAttribute('aria-label','Отмена');
 if(destination.length)btn(actions,'↑',()=>movePicker(source,parts,name,destination.slice(0,-1))).setAttribute('aria-label','На уровень выше');
 el('h2',main,'Куда переместить файл');
 el('p',main,[source==='jackson'?'jackson':'Мои файлы',...destination.map(fileTitle)].join(' / '));
 const submit=btn(main,'Переместить сюда',async()=>{
  submit.disabled=true;
  const r=await fileRequest('move_file',source,parts,{name,destination});
  if(r.moved){note('Файл перемещён');go('files')}else submit.disabled=false;
 },'wide primary');
 submit.disabled=JSON.stringify(parts)===JSON.stringify(destination);
 const result=await fileRequest('files',source,destination);
 if(rev!==current||!result.items)return;
 for(const entry of result.items.filter(item=>item.folder)){
  btn(main,fileTitle(entry.name),()=>movePicker(source,parts,name,[...destination,entry.name]),'wide','files');
 }
}
let fileEdit=null;
function closeFilePreview(){
 const editor=fileEdit;
 if(editor&&editor.field.value!==editor.saved){
  confirmAction('Закрыть файл?', 'Изменения ещё не сохранены.',finishFilePreview);
  return;
 }
 finishFilePreview();
}
function finishFilePreview(){
 fileEdit=null;request('clearPreview');go('files');
}
async function openFile(source,parts,name){
 const current=reset('fileview');
 fileEdit=null;
 const controls=el('div',main,'','full-file-actions');
 btn(controls,'×',closeFilePreview).setAttribute('aria-label','Закрыть просмотр');
 const loading=el('p',main,'Открываем файл…');
 const result=await fileRequest('previewFile',source,parts,{name});
 if(current!==rev)return;
 loading.remove();
 if(result.error){
  el('p',main,result.error);
  if(source==='jackson')btn(main,'Открыть на Фёдоре',()=>fileRequest('open_file',source,parts,{name}),'wide','desktop');
  return;
 }
 if(result.kind==='photo'){
  const image=el('img',main,'','full-file-photo');
  image.alt=name;image.src='data:image/jpeg;base64,'+result.image;
 }else if(result.kind==='video'){
  btn(main,'Воспроизвести',()=>request('playVideo',{id:result.id}),'wide primary','play');
  request('playVideo',{id:result.id});
 }else{
  const editor=el('textarea',main,'','full-file-editor');
  editor.value=result.text;editor.setAttribute('aria-label',name);
  const state={field:editor,saved:result.text,version:result.version};fileEdit=state;
  const save=btn(controls,'Сохранить',async()=>{
   const text=editor.value;
   save.disabled=true;
   const r=await fileRequest('edit_file',source,parts,{name,text,version:state.version});
   if(r.saved){state.saved=text;state.version=r.version;note('Файл сохранён')}
   save.disabled=editor.value===state.saved;
  },'primary');
  save.disabled=true;editor.oninput=()=>save.disabled=editor.value===state.saved;
 }
}
async function archive(current){
 btn(main,'Снять страницу',()=>request('camera'),'wide primary','camera');
 btn(main,'Выбрать фото',()=>request('photo'),'wide','files');
 const r=await request('archive');if(current!==rev||r.error)return;
 if(!r.list.length){el('p',main,'Здесь появятся страницы, снятые камерой.');return}
 const chosen=new Set();
 const pdf=btn(main,'Выбери страницы для PDF',()=>request('export',{id:[...chosen].join(',')}),'wide');pdf.disabled=true;
 r.list.forEach(id=>{
  const row=item(main,new Date(+id.split('.')[0]).toLocaleString('ru-RU'),'JPEG','doc');
  const c=el('input',row);c.type='checkbox';c.style.width='24px';c.setAttribute('aria-label','Включить в PDF');
  c.onchange=()=>{if(c.checked)chosen.add(id);else chosen.delete(id);pdf.disabled=!chosen.size;pdf.textContent='Сохранить PDF · '+chosen.size};
  btn(row,'Открыть',()=>showScan(id));
 });
}
async function showScan(id){
 const cur=reset('archive','Скан документа');
 const r=await request('preview',{id});if(cur!==rev||r.error)return;
 el('img',main).src='data:image/jpeg;base64,'+r.data;
 btn(main,'Спросить у ИИ',()=>{attachment=id;go('chat')},'wide primary','chat');
 const row=el('div',main,'','row');
 btn(row,'В Scans',()=>saveCopy('Scans',{scan:id}),'','doc');
 btn(row,'В Photos',()=>saveCopy('Photos',{scan:id}),'','camera');
 btn(main,'Сохранить PDF',()=>request('export',{id}),'wide','doc');
 btn(main,'Все сканы',()=>go('archive'),'wide','files');
}
function chat(){
 btn(main,'История чатов',()=>go('threads'),'wide','chat');
 const service=el('div',main);request('home').then(r=>{if(r.apps){launch(service,r.apps.find(a=>a.id==='OmniRoute'));iconsFor(r.apps)}});
 historyLog.forEach(m=>el('section',main,m.text,'bubble '+m.role));

 if(attachment)btn(main,'Скан прикреплён · Убрать',()=>{attachment='';go('chat')},'wide','doc');
 const field=el('textarea',main);field.rows=3;field.placeholder='Задай вопрос';field.value=draft;field.oninput=()=>draft=field.value;
 async function send(){
  if(busy)return;busy=true;const text=field.value.trim();const scan=attachment||undefined;
  sendButton.disabled=true;sendButton.textContent='Жду ответ…';field.disabled=true;
  const r=await request('chat',{text,scan,history:historyLog.slice(-8)});busy=false;
  if(!r.error){historyLog.push({role:'user',text},{role:'assistant',text:r.answer});draft='';attachment='';await request('saveThread',{id:thread,messages:historyLog})}
  if(screen==='chat')go('chat');else if(!r.error)note('Ответ готов');
 }
 const sendButton=btn(main,busy?'Жду ответ…':'Отправить',()=>{
  if(!field.value.trim())return note('Введи вопрос');
  confirmAction('Отправить в OmniRoute?',(attachment?'Снимок, вопрос':'Вопрос')+' и до восьми предыдущих сообщений получит выбранная модель. Она может быть облачной.',send);
 },'primary wide','chat');sendButton.disabled=busy;field.disabled=busy;
 if(historyLog.length&&!busy)btn(main,'Сохранить чат на ноутбуке',()=>saveCopy('Chats',{messages:historyLog}),'wide','doc');
 if(historyLog.length&&!busy)btn(main,'Новый диалог',()=>{historyLog=[];thread=Date.now();draft='';attachment='';go('chat')},'wide');
 window.scrollTo(0,document.body.scrollHeight);
}


let terminalSession=null,terminalSequence=0;
function closeTerminal(){
 if(!terminalSession)return;
 const old=terminalSession;
 terminalSession=null;
 Phone.terminalClose(old.id);
 old.resize.disconnect();
 old.term.dispose();
}
function showTerminal(opencode,vps=false){
 const current=reset('terminal',vps?'VPS · Терминал':opencode?'OpenCode CLI':'Терминал');
 const area=el('div',main,'','terminal-area');
 const bar=el('div',area,'','terminal-toolbar');
 const status=el('span',bar,vps?'Подключение к VPS…':'Подключение к Фёдору…','terminal-status');
 btn(bar,'Клавиатура',()=>term.focus());
 const host=el('div',area,'','terminal-host');
 const keys=el('div',area,'','terminal-keys');
 const term=new Terminal({
  cursorBlink:true,scrollback:2000,fontFamily:'monospace',fontSize:14,minimumContrastRatio:2,
  theme:{background:'#100d19',foreground:'#eee3fb',cursor:'#c690ff'}
 });
 const fit=new FitAddon.FitAddon();
 term.loadAddon(fit);
 term.open(host);
 const id=++terminalSequence;
 let ctrl=false,ready=false,started=false;
 const send=data=>{
  if(terminalSession?.id!==id||!ready)return;
  if(ctrl){
   ctrl=false;
   ctrlButton.classList.remove('on');
   if(data.length===1&&/^[a-z]$/i.test(data))data=String.fromCharCode(data.toUpperCase().charCodeAt(0)-64);
  }
  Phone.terminalInput(id,data);
 };
 const ctrlButton=btn(keys,'Ctrl',()=>{ctrl=!ctrl;ctrlButton.classList.toggle('on',ctrl)});
 for(const [label,code] of [['Esc','\x1b'],['Tab','\t'],['↑','\x1b[A'],['↓','\x1b[B'],['←','\x1b[D'],['→','\x1b[C']]){
  btn(keys,label,()=>send(code));
 }
 btn(keys,'Ctrl+C',()=>send('\x03'));
 btn(keys,'Enter',()=>send('\r'));
 term.onData(send);
 term.onResize(({cols,rows})=>Phone.terminalResize(id,cols,rows));
 const resize=new ResizeObserver(()=>{if(terminalSession?.id===id)fit.fit()});
 resize.observe(host);
 terminalSession={id,term,resize,status,vps,waiting:false,setReady(v){ready=v;started=started||v},
  retry(){
   if(current!==rev||terminalSession?.id!==id)return;
   if(!vps&&!connectedToFedora()){
    status.textContent=connectionLabels[sshState]||connectionLabels.connecting;
    this.waiting=true;
    return;
   }
   this.waiting=false;fit.fit();
   Phone.terminalOpen(id,term.cols,term.rows,opencode&&!started,vps);
  }
 };
 requestAnimationFrame(()=>terminalSession?.id===id&&terminalSession.retry());

}
function terminalOutput(id,base64){
 if(terminalSession?.id!==id)return;
 const bytes=Uint8Array.from(atob(base64),ch=>ch.charCodeAt(0));
 terminalSession.term.write(bytes,()=>Phone.terminalAck(id));
}
function terminalStatus(id,message){
 if(terminalSession?.id!==id)return;
 terminalSession.setReady(!message);
 terminalSession.status.textContent=message||(terminalSession.vps?'VPS · SSH':'Фёдор · SSH');
 if(message==='Ждём подключения к Фёдору'){
  terminalSession.waiting=true;
 }else if(message){
  const bar=terminalSession.status.parentElement;
  if(!bar.querySelector('.terminal-retry'))btn(bar,'Новый сеанс',()=>showTerminal(false,terminalSession?.vps),'terminal-retry');
 }
}


let laptopSequence=0,laptopSession=null;
function stopLaptopCamera(){
 if(!laptopSession)return;
 laptopSession=null;
 Phone.laptopCameraStop();
}
function showLaptopCamera(current){
 const status=el('p',main,'Камера выключена','camera-status');
 const image=el('img',main,'','laptop-camera-frame');
 image.alt='Изображение с камеры Фёдора';image.hidden=true;
 const controls=el('div',main,'','row');
 const start=record=>{
  if(!connectedToFedora()){status.textContent=connectionLabels[sshState]||connectionLabels.connecting;return}
  const id=++laptopSequence;
  laptopSession={id,image,status,record,started:false};
  status.textContent=record?'Запуск записи…':'Открываем камеру…';
  image.hidden=true;
  Phone.laptopCameraStart(id,record);
 };
 btn(controls,'Смотреть',()=>start(false),'','play');
 btn(controls,'Запись',()=>confirmAction('Записать видео с камеры?','Видео без звука сохранится на Фёдоре.',()=>start(true)),'','camera');
 btn(controls,'Стоп',()=>{
  stopLaptopCamera();image.hidden=true;image.removeAttribute('src');
  status.textContent='Камера выключена';refreshStorage();
 },'stop','stop');
 const disk=el('section',main);
 el('h2',disk,'Диск Фёдора');
 const progress=el('progress',disk);progress.max=100;progress.hidden=true;
 const capacity=el('p',disk,'');
 async function refreshStorage(){
  const r=await request('camera_storage');
  if(rev!==current)return;
  if(r.error){capacity.textContent=connectionLabels[sshState]||r.error;return}
  progress.hidden=false;progress.value=r.used;capacity.textContent='Свободно '+r.free+' ГБ · занято '+r.used+'%';
 }
 btn(disk,'Обновить',refreshStorage,'','refresh');
 btn(main,'Открыть записи',()=>browse('jackson',['My Fedora','Photos','Recordings']),'wide','files');
 el('small',main,'Видео сохраняются в My Fedora / Photos / Recordings.');
 refreshStorage();
}
function laptopCameraFrame(id,data){
 const view=laptopSession;
 if(view?.id!==id)return;
 if(!view.started){
  view.started=true;
  view.status.textContent=view.record?'Идёт запись · без звука':'Прямой эфир';
 }
 view.image.src='data:image/jpeg;base64,'+data;
 view.image.hidden=false;
}
function laptopCameraStatus(id,text){
 if(laptopSession?.id===id){laptopSession.status.textContent=text;laptopSession.image.hidden=true}
}
