// Optional local smoke test. Requires Playwright and Chrome. Uses no live devices.
const { chromium }=require('playwright')
const assert=require('node:assert/strict')
const {pathToFileURL}=require('node:url')
const path=require('node:path')

async function check(){
  const browser=await chromium.launch({headless:true,channel:'chrome'})
  try {
    const page=await browser.newPage({viewport:{width:1000,height:758},locale:'zh-CN',timezoneId:'Asia/Shanghai'})
    const errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    await page.addInitScript(()=>{
      const sample={Dir:'D:\\家庭影像',Name:'书房电脑',Active:true,Login:false,Paused:false,Pairing:false,Busy:0,Count:6572,Bytes:78040350720,Free:1340744310784,IPs:['192.168.1.20'],Phones:[]}
      let owner=''
      window.sample=sample
      window.go={main:{Panel:{
        State:async()=>structuredClone(sample),
        MigrationLog:async id=>({Rows:(sample.Log||[]).filter(b=>b.Device===id),Warning:''}),
        LocalArchive:async()=>{window.scans=(window.scans||0)+1;return structuredClone(sample.Legacy||[])},
        OpenHistory:async id=>window.historyDevice=id,
        Pause:async v=>sample.Paused=v, Login:async v=>sample.Login=v,
        QR:async(ip,id)=>{owner=id;sample.Pairing=true;return 'data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=='},
        CancelQR:async()=>sample.Pairing=false,
        Rename:async(id,label)=>sample.Phones.find(p=>p.ID===id).Alias=label,
        Revoke:async id=>sample.Phones.find(p=>p.ID===id).Revoked=true,
        OpenDevice:async id=>window.openedDevice=id,
      }}}
      window.receive=(n)=>{
        const phone={ID:['c47d21','612a71','0be221'][n],Owner:owner,Alias:'',Name:'Android',Revoked:false,
          Bytes:[49240350720,28800000000,0][n],Count:[4108,2464,0][n],Last:[1776583300,1776570800,0][n],
          Earliest:n===0?1725116700000:1750093700000,Latest:1773184010000,
          Recent:[{End:1776583300,Count:31,Bytes:224674561, Earliest:1772094000000,Latest:1773184010000,Moved:25,Freed:177243880},
            {End:1776453220,Count:12,Bytes:86234567,Earliest:1771083000000,Latest:1772036300000}]}
        if(n===2)Object.assign(phone,{Recent:[],Earliest:0,Latest:0})
        sample.Phones.push(phone)
        sample.Pairing=false
        document.dispatchEvent(new Event('visibilitychange'))
      }
    })
    await page.goto(pathToFileURL(path.resolve(__dirname,'../desktop/web/index.html')).href)
    if(process.env.GUIJIA_SCREENSHOTS)await page.addStyleTag({content:'#tip{visibility:hidden}'})
    const click=selector=>page.locator(selector).first().click()
    const expectText=(id,str)=>page.waitForFunction(([id,str])=>document.getElementById(id).textContent.includes(str),[id,str])
    async function add(n,label){
      await click('#action')
      await page.waitForSelector('#pair[open]')
      await page.evaluate(n=>window.receive(n),n)
      await page.waitForSelector('#alias[open]')
      await page.fill('#aliasName',label)
      await click('#saveAlias')
      await expectText('phones',label)
    }
    await expectText('phones','第一台手机')
    // Reproduce the first-run case without reading a real family configuration.
    await page.evaluate(async()=>{
      window.startState=structuredClone(sample)
      Object.assign(sample,{Count:0,Bytes:0,Phones:[{ID:'first',Name:'Android',Alias:'爸爸',Count:0,Bytes:0,Last:0}]})
      await refresh(true)
    })
    assert.equal(await page.locator('.edit-name').count(),1,'A paired member needs a visible rename control')
    assert.equal(await page.innerText('#title'),'已配对，等待首次归档')
    assert.match(await page.innerText('#desc'),/立即归档/)
    assert.doesNotMatch(await page.innerText('#phones'),/暂无日期/)
    await click('.edit-name')
    assert.equal(await page.inputValue('#aliasName'),'爸爸')
    await page.fill('#aliasName','测试取消')
    await click('#skipName')
    await expectText('phones','爸爸')
    await click('.edit-name')
    await page.fill('#aliasName',' 家人甲 ')
    await page.keyboard.press('Enter')
    await expectText('phones','家人甲')
    await page.evaluate(async()=>{sample.LastSeen={first:1776583300};await refresh(true)})
    await expectText('phones','最近联系')
    await page.evaluate(async()=>{
      sample.Legacy=[{DeviceID:'first',Folder:'旧手机相册',Count:123,Bytes:536870912,Videos:5,Empty:2,Earliest:1628600000000,Latest:1656400000000}]
      window.scansBefore=scans
      await refresh(true)
      await refresh(true)
    })
    assert(await page.evaluate(()=>scans===scansBefore))
    await click('#rescan')
    await expectText('count','123')
    await expectText('title','历史归档已就绪')
    if (process.env.GUIJIA_SCREENSHOTS) await page.screenshot({path:'docs/paired-preview.png',fullPage:true})
    await click('.details')
    await expectText('memberName','家人甲')
    await expectText('localList','118 张图片 · 5 个视频')
    await expectText('localList','2 个空文件未计入')
    await click('#showLog')
    await expectText('logRows','暂无迁移日志')
    await click('#migrations [data-close]')
    await click('#deviceList button')
    assert.equal(await page.evaluate(()=>window.historyDevice),'first')
    await click('#member [data-close]')
    await click('.edit-name')
    await click('#restoreName')
    await click('#saveAlias')
    await expectText('phones','Android')
    await page.evaluate(async()=>{Object.assign(sample,window.startState,{LastSeen:{},Legacy:[]});await refresh(true)})
    await add(0,'妈妈')
    await add(1,'爸爸')
    await expectText('paired','2 人 · 2 台')
    if(process.env.GUIJIA_SCREENSHOTS)await page.screenshot({path:'docs/desktop-preview.png',fullPage:true})
    await click('.details')
    await expectText('memberName','妈妈')
    await expectText('history','手机移除 25 项')
    await expectText('memberDates','2024')
    if(process.env.GUIJIA_SCREENSHOTS)await page.screenshot({path:'docs/family-preview.png'})
    await click('#morePhone')
    await page.waitForSelector('#pair[open]')
    await page.evaluate(()=>window.receive(2))
    await page.waitForSelector('#member[open]')
    await expectText('paired','2 人 · 3 台')
    assert.equal(await page.locator('#deviceList .row').count(),2)
    await page.evaluate(()=>{
      const now=Date.now()
      const record={Device:'c47d21',Count:2,Bytes:3145728,Moved:1,Freed:1048576,Finished:true,Errors:0,Start:now-63000,End:now}
      sample.Log=[record,{...record,Device:'612a71',Count:200},{...record,Device:'0be221',Start:now-900000000,End:now-899999000,Moved:0,Freed:0,Errors:1,Issue:'归档盘不可用或空间不足',Finished:false}]
    })
    await click('#showLog')
    await expectText('logTotal','2 批')
    await expectText('logAdded','4 项')
    await expectText('logMoved','1 项')
    await expectText('logRows','1 分 3 秒')
    await expectText('logRows','未收到结束报告')
    await expectText('logRows','空间不足')
    if(process.env.GUIJIA_SCREENSHOTS)await page.screenshot({path:'docs/log-preview.png'})
    await page.selectOption('#logDays','7')
    await expectText('logTotal','1 批')
    await click('#logIssues')
    await expectText('logTotal','0 批')
    await page.selectOption('#logDays','62')
    await expectText('logTotal','1 批')
    await page.selectOption('#logDevice','c47d21')
    await expectText('logTotal','0 批')
    await click('#logIssues')
    await page.evaluate(()=>sample.Log=Array(28).fill(sample.Log[0]))
    await click('#logRefresh')
    await expectText('logTotal','28 批')
    assert.equal(await page.locator('#logRows .row').count(),25)
    await click('#logMore')
    assert.equal(await page.locator('#logRows .row').count(),28)
    await click('#migrations [data-close]')
    await click('#deviceList button')
    assert.equal(await page.evaluate(()=>window.openedDevice),'c47d21')
    await page.locator('#deviceList .row').first().locator('button').last().click()
    await expectText('forgetName','妈妈')
    await click('#forget')
    await expectText('paired','2 人 · 2 台')
    await expectText('history','新增 31 项')
    await click('#labelMember')
    await page.fill('#aliasName','家人 A')
    await click('#saveAlias')
    await expectText('memberName','家人 A')
    await click('#member [data-close]')
    await click('#pause')
    await expectText('title','已暂停接收')
    await click('#pause')
    await page.setViewportSize({width:805,height:600})
    assert(await page.evaluate(()=>document.body.scrollWidth<=innerWidth))
    assert.deepEqual(errors,[])
    console.log('PASS: first pairing, inline rename, cancel, reset, historical archive, migration totals, filters, pagination, refresh, group, open, revoke, pause, compact layout')
  }finally{await browser.close()}
}
check().catch(e=>{console.error(e);process.exitCode=1})
