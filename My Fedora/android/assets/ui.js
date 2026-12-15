'use strict';
const $=s=>document.querySelector(s), main=$('main'), nav=$('nav');
const paths={
 gear:'M9 3l1-2h4l1 2 2 1 2-1 3 4-2 2v5l2 2-3 4-2-1-2 1-1 3h-4l-1-3-2-1-2 1-3-4 2-2V9L2 7l3-4 2 1z M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0',
 back:'M20 12H4m7-7-7 7 7 7',arrow:'M9 5l7 7-7 7',code:'M7 7l-5 5 5 5 M17 7l5 5-5 5 M14 4l-4 16',
 desktop:'M2 4h20v13H2z M12 17v4 M7 21h10',
 route:'M5 6v12M5 12c10 0 5-6 14-6M5 12c10 0 5 6 14 6 M16 3l3 3-3 3 M16 15l3 3-3 3',
 shield:'M12 2l9 4v6q-1 7-9 10-8-3-9-10V6z M8 12l3 3 5-6',
 home:'M3 10 12 3l9 7v10H3z M9 20v-7h6v7',
 chat:'M4 4h16v13H9l-5 4z M8 9h8 M8 13h5',
 camera:'M3 7h4l2-3h6l2 3h4v13H3z M16 13a4 4 0 1 1-8 0 4 4 0 1 1 8 0',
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
function reply(id,json){if(callbacks.has(id)){const value=JSON.parse(json);callbacks.get(id)(value);callbacks.delete(id);if(value.error)note(value.error)}}
const tabs=['home','chat','camera','files','apps'];
tabs.forEach((key,i)=>{
 const b=btn(nav,['Главная','ИИ-чат','','Файлы','Приложения'][i],()=>key==='camera'?request('camera'):go(key),i===2?'cam':'',key);
 if(i===2)b.setAttribute('aria-label','Сканировать документ');
});
let timer=0,thread=Date.now(),unlocked=false,trail=[],sortKey='ram',reverse=false,mutating=false;
const nameMap={home:'My Fedora',tasks:'Диспетчер задач',apps:'Приложения',archive:'Мои сканы',chat:'ИИ-чат',files:'Файлы',settings:'Настройки',threads:'История чатов'};
function lockUI(){unlocked=false;rev++;clearTimeout(timer);main.replaceChildren();if($('dialog').open)$('dialog').close()}
function loggedIn(){unlocked=true;go('home')}
function backPage(){
 if($('dialog').open)return $('dialog').close();
 if(screen==='files'&&path.length){path.pop();return go('files')}
 if(screen==='home')return request('quit');
 go(({archive:'files',threads:'chat'})[screen]||'home');
}
$('#settings').innerHTML=svg('gear');$('#settings').onclick=()=>go('settings');
$('#back').innerHTML=svg('back');$('#back').onclick=backPage;
function reset(key,title){
 rev++;clearTimeout(timer);screen=key;main.replaceChildren();window.scrollTo(0,0);
 main.classList.remove('enter');void main.offsetWidth;main.classList.add('enter');
 [...nav.children].forEach((e,i)=>e.classList.toggle('on',tabs[i]===key||(key==='tasks'&&i===4)||(key==='archive'&&i===3)||(key==='threads'&&i===1)));
 $('header strong').textContent=title||nameMap[key];$('#back').hidden=key==='home';$('#settings').hidden=key==='settings';
 $('header').classList.toggle('root',key==='home');return rev;
}
function item(parent,name,desc,icon){
 const row=el('div',parent,'','item');row.insertAdjacentHTML('afterbegin',svg(icon));
 const box=el('div',row);el('b',box,name);el('small',box,desc);return row;
}
async function settings(){
 const id=rev,p=await request('profile');if(rev!==id)return;
 el('h2',main,'Подключение');
 item(main,p.user+'@'+p.host,'SSH · порт 22','link');
 btn(main,'Изменить подключение',()=>request('logout'),'wide');
 el('h2',main,'Безопасность');
 item(main,'Биометрия',p.bio?'Включена':'Включи при входе по паролю','shield');
 if(p.bio)btn(main,'Отключить биометрию',()=>confirmAction('Отключить быстрый вход?','При следующем входе потребуется пароль SSH.',async()=>{await request('forgetBio');go('settings')}),'wide');
 el('h2',main,'На телефоне');
 btn(main,'История чатов',()=>go('threads'),'wide','chat');
 btn(main,'Архив сканов',()=>go('archive'),'wide','doc');
 btn(main,'Выйти и заблокировать',()=>request('logout'),'wide stop');
 el('small',main,'My Fedora  ·  0.3.0');
}
async function saveCopy(bucket,data){
 const r=await request('save',{bucket,...data});
 if(r.saved)note('Сохранено в My Fedora/'+r.saved);
}
function launch(parent,a){
 const row=item(parent,a.name,a.active?(a.refs?.length?'Открыто в Fedora':'Работает'):'Остановлено',({OpenCode:'code',RustDesk:'desktop',OmniRoute:'route'})[a.id]||'apps');
 if(a.active)row.querySelector('small').className='good';
 const change=async()=>{
   if(mutating)return;
   mutating=true;b.disabled=true;b.textContent='…';
   const r=await request(a.active?'stop':'start',{id:a.id,refs:a.refs,own:a.own});
   mutating=false;
   if(!r.error){
     const tmp=document.createElement('div');launch(tmp,r);row.replaceWith(tmp.firstChild);
     note(r.active?(a.active?'Программа ещё работает':'Приложение запущено'):(a.active?'Остановлено':'Ожидаем запуска окна'));
   }else {b.disabled=false;b.textContent='Повторить'}
 };
 const b=btn(row,a.active?'Стоп':'Запуск',()=>a.active?confirmAction('Остановить '+a.name+'?',(a.refs?.length?'Будут закрыты и запуски с рабочего стола. ':'')+'Несохранённые изменения могут потеряться.',change):change(),a.active?'stop':'start');
}
function filterList(data,paint){
 const f=el('input',main);f.placeholder='Поиск по названию';f.type='search';
 const list=el('div',main);
 f.oninput=()=>{list.replaceChildren();let matches=data.filter(a=>a.name.toLowerCase().includes(f.value.toLowerCase()));
 if(!matches.length)el('p',list,'Ничего не найдено');matches.forEach(a=>paint(list,a))};f.oninput();return f;
}
function graph(parent,k,title){
 const box=el('div',parent,'','chart '+k);el('small',box,title);el('b',box,'—');
 const chart=document.createElementNS('http://www.w3.org/2000/svg','svg');
 chart.setAttribute('viewBox','0 0 200 68');chart.setAttribute('preserveAspectRatio','none');
 chart.innerHTML='<path class="grid" d="M0 16H200 M0 34H200 M0 52H200"/><path class="area"/><path class="line"/>';box.appendChild(chart);
}
function update(r){
 trail.push({cpu:r.cpu,ram:r.ram});trail=trail.slice(-25);
 for(const k of ['cpu','ram']){
  const box=$('.chart.'+k);if(!box)continue;
  box.querySelector('b').textContent=r[k]+'%';
  const pts=trail.map((a,i)=>[(25-trail.length+i)*200/24,65-a[k]*.62]);
  if(pts.length===1)pts.unshift([191,pts[0][1]]);
  const line='M'+pts.map(p=>p.join(',')).join(' L');
  box.querySelector('.line').setAttribute('d',line);
  box.querySelector('.area').setAttribute('d',line+' L200 68 L'+pts[0][0]+' 68 Z');
 }
 $('.summary').textContent=r.count+' процессов   ·   '+r.total+' ГБ RAM   ·   '+new Date().toLocaleTimeString('ru-RU');
}
function monitor(){
 const card=el('section',main,'','monitor');
 const head=el('div',card,'','monitorTitle');el('b',head,screen==='home'?'Диспетчер задач':'Производительность');
 if(screen==='home'){
  head.insertAdjacentHTML('beforeend',svg('arrow'));card.tabIndex=0;card.setAttribute('role','button');card.onclick=()=>go('tasks');
  card.onkeydown=e=>{if(e.key==='Enter')go('tasks')};
 }
 const graphs=el('div',card,'','row');graph(graphs,'cpu','Процессор');graph(graphs,'ram','Память');
 el('small',card,'Загрузка…','summary');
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
 for(const [k,label] of [['name','Имя'],['cpu','CPU'],['ram','МБ']]){
  const b=btn(line,label,()=>{reverse=k===sortKey?!reverse:false;sortKey=k;paint();mark()});b.dataset.key=k;b.dataset.label=label;
 }
 function mark(){for(const b of line.children)b.textContent=b.dataset.label+(sortKey===b.dataset.key?(reverse?' ↑':' ↓'):'')}
 mark();input.oninput=paint;return data=>{records=data;paint()};
}
async function watch(key,current){
 monitor();let services,paint;
 if(key==='home'){
  el('h2',main,'Сервисы');services=el('div',main,'','services');
  btn(main,'Открыть RustDesk',()=>request('viewer'),'wide','desktop');
  const row=el('div',main,'','row');
  btn(row,'Сканы',()=>go('archive'),'','doc');btn(row,'Приложения',()=>go('apps'),'','apps');
 }else{
  const bar=el('div',main,'','monitorTitle');el('h2',bar,'Процессы');btn(bar,'Приложения',()=>go('apps'),'','apps');paint=taskTable();
 }
 async function tick(){
   if(current!==rev||!unlocked)return;
   if(!document.hidden&&!$('dialog').open&&!mutating){
     const r=await request(key);
     if(current!==rev||!unlocked)return;
     if(r.error){
       $('.summary').textContent='Обновление остановлено';
       btn(main,'Повторить',()=>go(key),'wide','refresh');btn(main,'Подключиться заново',()=>request('logout'),'wide');return;
     }
     update(r);
     if(!$('dialog').open&&!mutating){
       if(paint)paint(r.tasks);
       else if(services.dataset.state!==JSON.stringify(r.apps)){
         services.dataset.state=JSON.stringify(r.apps);services.replaceChildren();r.apps.forEach(a=>launch(services,a));
       }
     }
   }
   if(current===rev)timer=setTimeout(tick,key==='tasks'?3000:6000);
 }
 return tick();
}
async function go(key){
 if(!unlocked)return;
 const current=reset(key);
 if(key==='settings')return settings();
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
 if(key==='files'){
  btn(main,'Мои сканы на телефоне',()=>go('archive'),'wide primary','doc');
  el('h2',main,'/home/jackson/'+path.join('/'));
  if(path.length)btn(main,'На уровень выше',()=>{path.pop();go('files')},'wide');
 }
 if(key==='apps')btn(main,'Диспетчер задач',()=>go('tasks'),'wide primary','tasks');
 const wait=el('p',main,'Подключаемся к Fedora…','wait');
 const r=await request(key,key==='files'?{path}:{});
 if(current!==rev)return;wait.remove();
 if(r.error){btn(main,'Войти заново',()=>request('logout'),'wide');return}
 if(key==='apps')filterList(r.apps.sort((a,b)=>Number(b.active)-Number(a.active)||a.name.localeCompare(b.name)),launch);
 if(key==='files')filterList(r.items,(list,a)=>{
   const e=item(list,a.name,a.folder?'Папка':Math.ceil(a.bytes/1024)+' КБ',a.folder?'files':'doc');
   if(a.folder)btn(e,'Открыть',()=>{path.push(a.name);go('files')});
 });
 btn(main,'Обновить',()=>go(key),'wide','refresh');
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
 const service=el('div',main);request('home').then(r=>{if(r.apps)launch(service,r.apps.find(a=>a.id==='OmniRoute'))});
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
