'use strict'
const $ = id => document.getElementById(id)
const api = window.go.main.Panel
let state, families = new Map(), toast, pending, previous = ''
let pairingFor = '', opened = '', editing = '', revoking = '', beforePair = new Set()
let changingCode = false
let archiveKey='', archiveGroups=[], archiveRev=0, scanBusy=false, scanFailed=false
const nameOf = p => p.Alias || p.Name
const active = group => group.phones.filter(p => !p.Revoked)
function bytes(n) {
  let i=0
  while (n>=1024 && i<4) {n/=1024; i++}
  return n.toFixed(i?1:0)+' '+['B','KB','MB','GB','TB'][i]
}
const stamp = unix => new Date(unix*1000).toLocaleString('zh-CN',{hour12:false})
const date = ms => new Date(ms).toLocaleDateString('zh-CN')
function range(d) {
  if (!d.Earliest) return '暂无日期'
  const first=date(d.Earliest), last=date(d.Latest)
  return first===last?first:first+' – '+last
}
function set(id,value) {
  if ($(id).textContent!==value) $(id).textContent=value
}
function node(tag, text='', css='') {
  const n=document.createElement(tag)
  if (text) n.textContent=text
  if (css) n.className=css
  return n
}
function button(label, fn, css='') {
  const b=node('button',label,css)
  b.onclick=()=>run(fn)
  return b
}
function message(v) {
  const box=$('tip'), parent=Array.from(document.querySelectorAll('dialog[open]')).at(-1)||document.body
  parent.append(box)
  box.hidden=false
  box.textContent=String(v)
  clearTimeout(toast)
  toast=setTimeout(()=>box.hidden=true,4500)
}
async function run(fn) {
  try {await fn(); await refresh(true)} catch(e) {message(e)}
}
function bind(id,fn) {$(id).onclick=()=>run(fn)}

function groupPhones(phones) {
  const rows=new Map()
  for (const p of phones) {
    const id=p.Owner||p.ID
    if (!rows.has(id)) rows.set(id,{id,root:p,phones:[],local:[],Count:0,Bytes:0,Last:0,Latest:0,Earliest:0,Seen:0})
    const g=rows.get(id)
    if (p.ID===id) g.root=p
    g.phones.push(p)
    g.Count+=p.Count
    g.Bytes+=p.Bytes
    g.Last=Math.max(g.Last,p.Last||0)
    g.Latest=Math.max(g.Latest,p.Latest||0)
    if (p.Earliest) g.Earliest=Math.min(g.Earliest||p.Earliest,p.Earliest)
    if (!p.Revoked) g.Seen=Math.max(g.Seen,state.LastSeen?.[p.ID]||0)
    for (const item of archiveGroups.filter(i=>i.DeviceID===p.ID)) {
      g.local.push(item)
      g.Count+=item.Count
      g.Bytes+=item.Bytes
      g.Latest=Math.max(g.Latest,item.Latest||0)
      if (item.Earliest) g.Earliest=Math.min(g.Earliest||item.Earliest,item.Earliest)
    }
  }
  return new Map([...rows].sort((a,b)=>b[1].Last-a[1].Last))
}
function editLabel(phone,paired=false) {
  editing=phone.ID
  set('aliasTitle',paired?'配对成功':'修改成员名称')
  set('aliasInfo',phone.Name+' · '+phone.ID.slice(0,6)+(paired?'。接下来在手机选择相册。':'。只更改电脑上的显示名称，文件夹和配对保持不变。'))
  set('skipName',paired?'稍后填写':'取消')
  $('aliasName').value=phone.Alias||''
  $('aliasName').placeholder=phone.Name
  $('alias').showModal()
  $('aliasName').select()
}
function renderMember(id) {
  const g=families.get(id)
  if (!g) return
  opened=id
  set('memberName',nameOf(g.root))
  set('memberCount',g.Count.toLocaleString()+' 项')
  set('memberBytes',bytes(g.Bytes))
  set('memberDates',range(g))
  $('morePhone').disabled=!state.Active || state.Paused
  const list=$('deviceList'), history=$('history'), records=[]
  $('localSection').hidden=!g.local.length
  $('localList').replaceChildren()
  for (const item of g.local) {
    const row=node('div','','row'), left=node('div'), right=node('div','','archive-data')
    left.append(node('b',item.Folder),node('p',range(item)+'　'+(item.Count-item.Videos).toLocaleString()+' 张图片 · '+item.Videos+' 个视频'))
    if (item.Empty) left.append(node('div',item.Empty+' 个空文件未计入','archive-warning'))
    if (item.Partial) left.append(node('div','部分目录无法读取','archive-warning'))
    right.append(node('b',item.Count.toLocaleString()+' 项 · '+bytes(item.Bytes)))
    row.append(left,right)
    $('localList').append(row)
  }
  list.replaceChildren()
  history.replaceChildren()
  for (const p of g.phones) {
    const row=node('div','','row'), left=node('div'), right=node('div','','line-actions')
    const title=p.Name+' · '+p.ID.slice(0,6)
    left.append(node('b',title+(p.Revoked?'　已解除':'')),
      node('p',p.Count+' 项 · '+bytes(p.Bytes)+' · '+(p.Last?stamp(p.Last):'等待首次归档')))
    if (!p.Revoked && state.LastSeen?.[p.ID]) left.append(node('p','最近联系 '+stamp(state.LastSeen[p.ID])))
    const hasLocal=g.local.some(item=>item.DeviceID===p.ID)
    if (hasLocal) right.append(button('历史目录',()=>api.OpenHistory(p.ID)))
    if (p.Count||hasLocal) right.append(button('打开文件',()=>api.OpenDevice(p.ID)))
    if (!p.Revoked) right.append(button('解除配对',()=>{
      revoking=p.ID
      set('forgetName',nameOf(g.root)+' / '+title)
      $('confirm').showModal()
    }))
    row.append(left,right)
    list.append(row)
    for (const b of p.Recent||[]) records.push({...b,title})
  }
  for (const b of records.sort((a,b)=>b.End-a.End).slice(0,12)) {
    const row=node('div','','row'), left=node('div'), right=node('div','','archive-data')
    left.append(node('b',stamp(b.End)),node('p',b.title+(b.Count?'　原文件 '+range(b):'')))
    right.append(node('b',b.Count?'新增 '+b.Count+' 项 · '+bytes(b.Bytes):'已归档文件'))
    if (b.Moved) right.append(node('p','手机移除 '+b.Moved+' 项 · '+bytes(b.Freed)))
    row.append(left,right)
    history.append(row)
  }
  if (!records.length) history.append(node('p',active(g).length?'尚未收到手机新文件。请在手机选好相册，点「立即归档」。默认保留今天和此前 30 天的文件。':'暂无手机归档记录。'))
}
function showMember(id) {
  renderMember(id)
  $('member').showModal()
}
let logItems=[],logPage=0,logRequest=0
function renderLog(more=false) {
  const since=Date.now()-Number($('logDays').value)*86400000
  const id=$('logDevice').value
  const rows=logItems.filter(b=>b.End>=since&&(!id||id===b.Device)&&(!$('logIssues').checked||b.Errors||!b.Finished))
  const list=$('logRows')
  if (!more) {
    logPage=0
    list.replaceChildren()
    list.scrollTop=0
    const sum=key=>rows.reduce((n,b)=>n+b[key],0)
    set('logTotal',rows.length.toLocaleString()+' 批')
    set('logAdded',sum('Count').toLocaleString()+' 项 · '+bytes(sum('Bytes')))
    set('logMoved',sum('Moved').toLocaleString()+' 项 · '+bytes(sum('Freed')))
    if (!rows.length) list.append(node('p',logItems.length?'当前筛选条件下没有记录。':'暂无迁移日志。手机开始传输后，这里会显示接收情况。'))
  }
  for (const b of rows.slice(logPage,logPage+25)) {
    const row=node('div','','row'), left=node('div'), right=node('div','','archive-data')
    const seconds=Math.max(0,Math.round((b.End-b.Start)/1000))
    const duration=seconds<1?'不足 1 秒':seconds<60?seconds+' 秒':Math.floor(seconds/60)+' 分 '+seconds%60+' 秒'
    left.append(node('b',stamp(b.Start/1000)), node('p',b.title+' · '+(b.Finished?'已结束 · '+duration:'未收到结束报告')))
    if (b.Errors) left.append(node('p','异常 '+b.Errors+' 次，最近一次为'+b.Issue,'issue'))
    right.append(node('b','电脑新增 '+b.Count+' 项 · '+bytes(b.Bytes)),
      node('p',b.Finished?'手机移除 '+b.Moved+' 项 · '+bytes(b.Freed):'手机移除量未知'))
    row.append(left,right)
    list.append(row)
  }
  logPage+=25
  $('logMore').hidden=logPage>=rows.length
}
async function loadLog() {
  const id=++logRequest, phones=families.get(opened).phones
  $('logRefresh').disabled=true
  try {
    const reports=await Promise.all(phones.map(p=>api.MigrationLog(p.ID)))
    if (id!==logRequest) return
    const warning=reports.find(r=>r.Warning)?.Warning
    $('logWarning').hidden=!warning
    set('logWarning',warning||'')
    logItems=reports.flatMap((r,i)=>r.Rows.filter(b=>b.Device===phones[i].ID)
      .map(b=>({...b,title:phones[i].Name+' · '+b.Device.slice(0,6)}))).sort((a,b)=>b.End-a.End)
    renderLog()
  } catch(e) {
    if (id===logRequest) {
      $('logWarning').hidden=false
      set('logWarning','日志读取失败，请稍后刷新。')
    }
  } finally {
    if (id===logRequest) $('logRefresh').disabled=false
  }
}
$('showLog').onclick=()=>{
  const g=families.get(opened)
  set('logTitle',nameOf(g.root)+' · 迁移日志')
  $('logDevice').replaceChildren(new Option('全部手机',''),...g.phones.map(p=>new Option(p.Name+' · '+p.ID.slice(0,6),p.ID)))
  $('logDays').value='62'
  $('logIssues').checked=false
  $('logWarning').hidden=true
  logItems=[]
  renderLog()
  set('logRows','正在读取…')
  $('migrations').showModal()
  loadLog()
}
$('migrations').onclose=()=>{logRequest++;logItems=[];$('logRows').replaceChildren()}
$('logRefresh').onclick=loadLog
$('logMore').onclick=()=>renderLog(true)
for(const id of ['logDays','logDevice','logIssues']) $(id).onchange=()=>renderLog()
function renderDevices(phones) {
  const key=JSON.stringify([phones,state.Active,state.Paused,state.LastSeen,archiveRev])
  if (previous===key) return
  previous=key
  families=groupPhones(phones)
  const list=$('phones')
  list.replaceChildren()
  set('paired',families.size+' 人 · '+phones.filter(p=>!p.Revoked).length+' 台已配对')
  function entry(name,desc) {
    const row=node('div','','phone')
    row.innerHTML='<svg class="ico"><use href="#mobile"/></svg>'
    const detail=node('div')
    detail.append(typeof name==='string'?node('b',name):name,node('p',desc))
    row.append(detail)
    list.append(row)
    return row
  }
  if (!phones.length) {
    const row=entry('给家人添加第一台手机','用归家扫码，选好相册即可。成员档案自动创建，无需注册。')
    row.append(button('添加手机',()=>$('action').click(),'details'))
  }
  for (const g of families.values()) {
    const paired=active(g).length
    const recent=g.Seen>g.Last?'最近联系 '+stamp(g.Seen):g.Last?'最近归档 '+stamp(g.Last):paired?'等待手机首次归档':''
    const desc=(paired?paired+' 台手机':'已解除配对')+'　'+recent
    const edit=button('',()=>editLabel(g.root),'edit-name')
    edit.setAttribute('aria-label','修改名称 '+nameOf(g.root))
    const icon=node('span')
    icon.innerHTML='<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m15 5 4 4M4 20l4.5-1L21 6.5 17.5 3 5 15.5z"/></svg>改名'
    edit.append(node('b',nameOf(g.root)),icon)
    const row=entry(edit,desc)
    const summary=node('section','','device-summary')
    if (g.Count) summary.append(node('b',g.Count.toLocaleString()+' 项 · '+bytes(g.Bytes)),node('span',range(g)))
    else if (paired) summary.append(node('span','尚未收到文件'))
    row.append(summary,button('查看记录',()=>showMember(g.id),'details'))
  }
  if ($('member').open) renderMember(opened)
}
async function scanHistory(manual=false) {
  if (scanBusy) return
  const key=archiveKey
  scanBusy=true
  $('rescan').disabled=true
  set('rescan','统计中…')
  try {
    const result=await api.LocalArchive()
    if (key!==archiveKey) return
    archiveGroups=result||[]
    scanFailed=false
    archiveRev++
    if (manual) message('历史统计已更新')
  } catch(e) {
    if (key===archiveKey) {scanFailed=true; message(e)}
  } finally {
    scanBusy=false
    $('rescan').disabled=false
    set('rescan','刷新历史统计')
    if (key===archiveKey) renderState()
    else if (state.Dir&&state.Phones?.length&&state.Free>0) scanHistory()
  }
}
async function readState() {
  const s=state=await api.State(), phones=s.Phones||[]
  const key=JSON.stringify([s.Dir,s.Free>0,phones.map(p=>p.ID)])
  if (archiveKey!==key) {
    archiveKey=key
    archiveGroups=[]
    scanFailed=false
    archiveRev++
    if (s.Dir && phones.length && s.Free>0) scanHistory()
  }
  renderState()
}
function renderState() {
  const s=state, phones=s.Phones||[]
  const paired=phones.filter(p=>!p.Revoked)
  const localCount=archiveGroups.reduce((n,i)=>n+i.Count,0)
  const localBytes=archiveGroups.reduce((n,i)=>n+i.Bytes,0)
  const isFirst=paired.length>0&&!paired.some(p=>p.Count||p.Last)
  const partial=archiveGroups.some(g=>g.Partial)
  $('rescan').hidden=!s.Dir||!phones.length
  set('host',s.Name)
  set('dir',s.Dir||'请选择有足够空间的本机文件夹')
  $('dir').title=s.Dir
  set('count',(s.Count+localCount).toLocaleString())
  set('bytes',bytes(s.Bytes+localBytes))
  set('statDetail',scanFailed?'历史统计失败，请刷新':partial?'部分历史目录未统计':localCount?'历史 '+localCount.toLocaleString()+' · 手机 '+s.Count.toLocaleString():'')
  set('byteDetail',localCount?'历史 '+bytes(localBytes)+' · 手机 '+bytes(s.Bytes):'')
  set('diskDetail',localCount?'接收时预留 2 GB':'')
  set('free',s.Dir?bytes(s.Free):'—')
  $('open').disabled=!s.Dir
  $('pause').hidden=!s.Active
  set('pause',s.Paused?'继续接收':'暂停接收')
  set('action',!s.Dir||!s.Active?'选择归档目录':s.Paused?'恢复接收':'＋ 添加家人手机')
  const ok=s.Active&&!s.Paused&&s.Free>2147483648&&s.IPs?.length
  $('badge').className=ok?'online':''
  set('badge',ok?'局域网接收已开启':s.Paused?'接收已暂停':'等待设置')
  let title='接收已就绪',desc='配对的手机可在同一局域网内自动归档。'
  if (!s.Dir) {title='给照片安个家';desc='选择保存位置，再用手机扫码配对。'}
  else if (s.Paused) {title='已暂停接收';desc='保留传输进度，恢复后继续。'}
  else if (!ok) {
    title='请检查接收设置'
    desc=s.Free<=2147483648?'请检查归档盘，剩余空间需大于 2 GB。':!s.IPs?.length?'请连接家庭局域网。':'请在设置中重新选择归档目录。'
  } else if (s.Busy) {title='正在处理归档';desc='正在接收或校验文件，请保持电脑唤醒。'}
  else if (!paired.length) {title='等待添加手机';desc='用手机上的归家扫码，选择要归档的相册。'}
  else if (isFirst) {
    title=localCount?'历史归档已就绪':'已配对，等待首次归档'
    desc='在手机上选好相册，点「立即归档」。仅发送超过保留期的文件。'
  }
  set('title',title)
  set('desc',s.Issue||desc)
  if (!$('options').open) $('login').checked=s.Login
  renderDevices(phones)
  if ($('pair').open&&!s.Pairing&&!changingCode) {
    const added=phones.find(p=>!beforePair.has(p.ID)&&!p.Revoked)
    $('pair').close()
    if (!added) message('二维码已过期或取消，请重新添加手机')
    else if (!added.Owner) editLabel(added,true)
    else {showMember(added.Owner);message('配对成功，请在手机选择相册')}
  }
}
async function refresh(force=false) {
  if (pending) {await pending; if (!force) return}
  if (!pending) pending=readState().finally(()=>pending=null)
  return pending
}
async function renew() {
  changingCode=true
  try {
    const url=await api.QR($('ips').value,pairingFor)
    $('qr').src=url
  } finally {changingCode=false}
}
async function pairFor(id) {
  if (!state.IPs?.length) throw '请先连接家庭网络'
  pairingFor=id
  beforePair=new Set((state.Phones||[]).map(p=>p.ID))
  set('pairTitle',id?'为「'+nameOf(families.get(id).root)+'」添加手机':'添加家人手机')
  $('ips').replaceChildren(...state.IPs.map(ip=>new Option(ip,ip)))
  if (pending) await pending
  await renew()
  if ($('member').open) $('member').close()
  if (!$('pair').open) $('pair').showModal()
}
bind('action',async()=>{
  if (!state) return
  if (!state.Dir||!state.Active) {await api.Pick();return}
  if (state.Paused) {await api.Pause(false);return}
  await pairFor('')
})
bind('morePhone',()=>pairFor(opened))
bind('labelMember',()=>editLabel(families.get(opened).root))
bind('renew',renew)
$('ips').onchange=()=>run(renew)
$('pair').onclose=()=>{api.CancelQR();$('qr').removeAttribute('src')}
bind('pause',()=>api.Pause(!state.Paused))
bind('settings',()=>$('options').showModal())
bind('pick',async()=>{await api.Pick();$('options').close()})
bind('open',()=>api.Open())
bind('forget',async()=>{await api.Revoke(revoking);$('confirm').close()})
bind('rescan',()=>scanHistory(true))
$('restoreName').onclick=()=>{$('aliasName').value='';$('aliasName').focus()}
bind('saveAlias',async()=>{
  if ($('saveAlias').disabled) return
  $('saveAlias').disabled=true
  try {
    const name=$('aliasName').value.trim()
    await api.Rename(editing,name)
    $('alias').close()
    message(name?'已保存成员名称':'已使用设备名称')
  } finally {$('saveAlias').disabled=false}
})
$('aliasName').onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing)$('saveAlias').click()}
$('login').onchange=()=>run(async()=>{try{await api.Login($('login').checked)}catch(e){$('login').checked=!$('login').checked;throw e}})
for (const b of document.querySelectorAll('[data-close]')) b.onclick=()=>b.closest('dialog').close()
async function loop(){
  if (!document.hidden) await refresh().catch(message)
  setTimeout(loop,$('pair').open||state?.Busy?1300:5500)
}
document.onvisibilitychange=()=>{if(!document.hidden)refresh().catch(message)}
loop()
