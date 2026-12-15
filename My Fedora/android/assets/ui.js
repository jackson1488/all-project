'use strict';
const $=s=>document.querySelector(s), main=$('main'), nav=$('nav');
const paths={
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
 const b=btn(nav,['Главная','ИИ-чат','','Файлы','Программы'][i],()=>key==='camera'?request('camera'):go(key),i===2?'cam':'',key);
 if(i===2)b.setAttribute('aria-label','Сканировать документ');
});
$('#settings').innerHTML=svg('link');$('#settings').onclick=()=>{resume=null;go('pair')};
function reset(key,title){
 rev++;screen=key;main.replaceChildren();window.scrollTo(0,0);
 main.classList.remove('enter');void main.offsetWidth;main.classList.add('enter');
 [...nav.children].forEach((e,i)=>e.classList.toggle('on',tabs[i]===key||(key==='tasks'&&i===4)||(key==='archive'&&i===3)));
 el('h1',main,title);return rev;
}
function item(parent,name,desc,icon){
 const row=el('div',parent,'','item');row.insertAdjacentHTML('afterbegin',svg(icon));
 const box=el('div',row);el('b',box,name);el('small',box,desc);return row;
}
let resume=null;
function loggedIn(){
 if(resume){const run=resume;resume=null;run()}else go('home');
}
function pair(){
 el('p',main,'Введи адрес и пароль в окне Android. Для сверки отпечатка запусти на ноутбуке My Fedora/ssh/fingerprint.sh. Пароль не сохраняется.');
 btn(main,'Войти по SSH',()=>request('login'),'wide primary','link');
 btn(main,'Отключиться',async()=>{await request('logout');resume=null;note('Сеанс завершён')},'wide');
}
async function saveCopy(bucket,data){
 const r=await request('save',{bucket,...data});
 if(r.saved)note('Сохранено в My Fedora/'+r.saved);
 else if(r.error==='Сначала войди по SSH'){
  resume=()=>{note('Соединение установлено. Повтори сохранение.')};
  request('login');
 }
}
function launch(parent,a){
 const row=item(parent,a.name,a.active?'Запущено через My Fedora':'Нет активного запуска',a.active?'tasks':'apps');
 if(a.active)row.querySelector('small').className='good';
 const change=async()=>{
   b.disabled=true;b.textContent='…';
   const r=await request(a.active?'stop':'start',{id:a.id});
   if(!r.error){a.active=r.active;const tmp=document.createElement('div');launch(tmp,a);row.replaceWith(tmp.firstChild);note(a.active?'Процесс запущен':'Активная группа не найдена или завершена')}
   else {b.disabled=false;b.textContent='Повторить'}
 };
 const b=btn(row,a.active?'Стоп':'Запуск',()=>a.active?confirmAction('Остановить '+a.name+'?','Несохранённые изменения могут потеряться.',change):change(),a.active?'stop':'');
}
function filterList(data,paint){
 const f=el('input',main);f.placeholder='Поиск по названию';f.type='search';
 const list=el('div',main);
 f.oninput=()=>{list.replaceChildren();let matches=data.filter(a=>a.name.toLowerCase().includes(f.value.toLowerCase()));
 if(!matches.length)el('p',list,'Ничего не найдено');matches.forEach(a=>paint(list,a))};f.oninput();return f;
}
async function go(key){
 const current=reset(key,({home:'Мой ноутбук',apps:'Программы',tasks:'Диспетчер задач',files:'Файлы',archive:'Мои сканы',chat:'ИИ-чат',pair:'Подключение'})[key]);
 if(key==='pair')return pair();
 if(key==='chat')return chat();
 if(key==='archive')return archive(current);
 if(key==='files'){
  btn(main,'Мои сканы на телефоне',()=>go('archive'),'wide primary','doc');
  el('h2',main,'/home/jackson/'+path.join('/'));
  if(path.length)btn(main,'На уровень выше',()=>{path.pop();go('files')},'wide');
 }
 if(key==='apps')btn(main,'Диспетчер задач',()=>go('tasks'),'wide primary','tasks');
 if(key==='tasks')btn(main,'К программам',()=>go('apps'),'wide','apps');
 if(key==='home'){
  const row=el('div',main,'','row');
  btn(row,'Мои сканы',()=>go('archive'),'','doc');btn(row,'Задачи',()=>go('tasks'),'','tasks');
 }
 const wait=el('p',main,'Подключаемся к Fedora…','wait');
 const r=await request(key,key==='files'?{path}:{});
 if(current!==rev)return;wait.remove();
 if(r.error){
  el('h2',main,'Ноутбук недоступен');el('p',main,'Камера и архив работают без подключения.');
  btn(main,'Настроить подключение',()=>go('pair'),'wide primary','link');btn(main,'Повторить',()=>go(key),'wide','refresh');return;
 }
 if(key==='home'){
  const hero=el('section',main,'','hero');el('p',hero,'В сети   /   jackson','good');
  const row=el('div',hero,'','row');el('b',row,r.ram+'%');el('b',row,String(r.load));
  const desc=el('div',hero,'','row');el('small',desc,'Занято RAM');el('small',desc,'Нагрузка за 1 мин');
  const bar=el('progress',hero);bar.max=100;bar.value=r.ram;
  el('h2',main,'Сервисы');r.apps.forEach(a=>launch(main,a));
  btn(main,'Открыть RustDesk на телефоне',()=>request('viewer'),'wide','play');
 }else if(key==='apps'){
  el('p',main,'Статус показывает только запуски My Fedora. Отдельные окна могут открыться в уже работающей программе.');
  filterList(r.apps.sort((a,b)=>Number(b.active)-Number(a.active)||a.name.localeCompare(b.name)),launch);
 }else if(key==='tasks'){
  const managed=await request('apps');if(current!==rev)return;
  if(managed.apps)managed.apps.filter(a=>a.active).forEach(a=>launch(main,a));
  el('h2',main,'Процессы jackson');el('small',main,'До 150 процессов с наибольшим RSS. CPU в среднем за время работы.');
  const row=el('div',main,'','row'), items=r.tasks.map(([pid,ram,cpu,name])=>({pid,ram:+ram,cpu:parseFloat(cpu.replace(',','.')),name}));
  const f=filterList(items,(list,a)=>{
   const e=item(list,a.name,'PID '+a.pid+'   ·   CPU '+a.cpu+'%','tasks');
   el('b',e,Math.round(a.ram/1024)+' МБ');
  });
  for(const k of ['ram','cpu'])btn(row,k.toUpperCase(),()=>{items.sort((a,b)=>b[k]-a[k]);f.oninput()});
 }else if(key==='files'){
  filterList(r.items,(list,a)=>{
   const e=item(list,a.name,a.folder?'Папка':Math.ceil(a.bytes/1024)+' КБ',a.folder?'files':'doc');
   if(a.folder)btn(e,'Открыть',()=>{path.push(a.name);go('files')});
  });
 }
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
 el('p',main,'OmniRoute · История этой сессии хранится в памяти телефона.');
 if(!historyLog.length)btn(main,'Запустить OmniRoute',async()=>{const r=await request('start',{id:'OmniRoute'});if(r.active)note('Запуск выполнен. Дождись готовности модели.')},'wide','play');
 historyLog.forEach(m=>el('section',main,m.text,'bubble '+m.role));
 btn(main,'Войти по SSH',()=>{resume=()=>note('Подключено');request('login')},'wide','link');
 if(attachment)btn(main,'Скан прикреплён · Убрать',()=>{attachment='';go('chat')},'wide','doc');
 const field=el('textarea',main);field.rows=3;field.placeholder='Задай вопрос';field.value=draft;field.oninput=()=>draft=field.value;
 async function send(){
  if(busy)return;busy=true;const text=field.value.trim();const scan=attachment||undefined;
  sendButton.disabled=true;sendButton.textContent='Жду ответ…';field.disabled=true;
  const r=await request('chat',{text,scan,history:historyLog.slice(-8)});busy=false;
  if(!r.error){historyLog.push({role:'user',text},{role:'assistant',text:r.answer});draft='';attachment=''}
  if(screen==='chat')go('chat');else if(!r.error)note('Ответ готов');
 }
 const sendButton=btn(main,busy?'Жду ответ…':'Отправить',()=>{
  if(!field.value.trim())return note('Введи вопрос');
  confirmAction('Отправить в OmniRoute?',(attachment?'Снимок, вопрос':'Вопрос')+' и до восьми предыдущих сообщений получит выбранная модель. Она может быть облачной.',send);
 },'primary wide','chat');sendButton.disabled=busy;field.disabled=busy;
 if(historyLog.length&&!busy)btn(main,'Сохранить чат на ноутбуке',()=>saveCopy('Chats',{messages:historyLog}),'wide','doc');
 if(historyLog.length&&!busy)btn(main,'Новый диалог',()=>{historyLog=[];go('chat')},'wide');
 window.scrollTo(0,document.body.scrollHeight);
}
go('home');
