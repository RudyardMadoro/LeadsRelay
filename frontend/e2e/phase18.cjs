// Run from the repository root after backend verify and frontend build.
// Requires Playwright, Chrome and Docker with cached Postgres and Mailpit images.
const { chromium } = require('playwright');
const { randomBytes, createHmac } = require('node:crypto');
const { spawn, execFileSync } = require('node:child_process');
const { once } = require('node:events');
const { createServer } = require('node:net');
const assert = require('node:assert/strict');
const fs = require('node:fs'), path = require('node:path');
const sleep = ms => new Promise(resolve => setTimeout(resolve,ms));
const secret = () => randomBytes(24).toString('hex');
const password = secret(), key = randomBytes(20);
const seed = [...key].map(n=>n.toString(2).padStart(8,'0')).join('').match(/.{5}/g)
  .map(s=>'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'[parseInt(s,2)]).join('');
function otp(){
  const msg=Buffer.alloc(8);
  msg.writeBigUInt64BE(BigInt(Math.floor(Date.now()/30000)));
  const h=createHmac('sha1',key).update(msg).digest();
  return String((h.readUInt32BE(h[19]&15)&0x7fffffff)%1000000).padStart(6,'0');
}
const root = path.resolve('frontend/dist/leadsrelay-frontend/browser');
const output = path.resolve('.tools/phase18');
fs.mkdirSync(output,{recursive:true});
const docker = (...args)=>execFileSync('docker',args,{windowsHide:true,encoding:'utf8'}).trim();
const published = (id,port)=>docker('port',id,port+'/tcp').split(':').pop();
let db,mail,app,browser,base,mailbox,page;
const errors=[];
const sql = query=>docker('exec',db,'psql','-U','postgres','-At','-v','ON_ERROR_STOP=1','-c',query);
async function until(action,description,tries=60){
  for(let i=0;i<tries;i++){const result=await action();if(result)return result;await sleep(500);}
  throw Error('Timed out waiting for '+description);
}
async function start(){
  const temp=createServer().listen(0,'127.0.0.1');
  await once(temp,'listening');
  const port=temp.address().port;
  temp.close();
  base='http://127.0.0.1:'+port;
  process.env.POSTGRES_PASSWORD=secret();
  db=docker('run','--rm','-d','--pull=never','-p','127.0.0.1::5432','-e','POSTGRES_PASSWORD','postgres:17.7-alpine');
  mail=docker('run','--rm','-d','--pull=never','-p','127.0.0.1::1025','-p','127.0.0.1::8025','axllent/mailpit:v1.27');
  mailbox='http://127.0.0.1:'+published(mail,8025)+'/api/v1/';
  const env={PATH:process.env.PATH,SystemRoot:process.env.SystemRoot,TEMP:process.env.TEMP,TMP:process.env.TMP,
    USERPROFILE:process.env.USERPROFILE,HOME:process.env.HOME,SPRING_PROFILES_ACTIVE:'local',
    DATABASE_URL:'jdbc:postgresql://127.0.0.1:'+published(db,5432)+'/postgres',POSTGRES_USER:'postgres',
    POSTGRES_PASSWORD:process.env.POSTGRES_PASSWORD,BACKEND_PORT:String(port),SERVER_ADDRESS:'127.0.0.1',
    SMTP_HOST:'127.0.0.1',SMTP_PORT:published(mail,1025),ALLOWED_ORIGIN:base,
    PRIVACY_URL:base+'/privacy',TERMS_URL:base+'/terms',PRIVACY_VERSION:'test',TERMS_VERSION:'test',
    CREDENTIAL_ENCRYPTION_KEY:secret(),OUTBOUND_DISPATCH_ENABLED:'false',PAYMENTS_ENABLED:'false',
    PAYMENT_COLLECTIONS_ENABLED:'false',APP_PLATFORM_DEMO:'true',PLATFORM_DEMO_PASSWORD:password,
    PLATFORM_DEMO_TOTP:seed,APP_BILLING_SANDBOX:'true'};
  const boot=async ()=>{
    let log='';
    const args=['-jar',path.resolve('backend/target/leadsrelay-backend-0.0.1-SNAPSHOT.jar')];
    app=spawn('java',args,{env,windowsHide:true});
    app.stdout.on('data',d=>log+=d);app.stderr.on('data',d=>log+=d);
    await until(async()=>{
      if(app.exitCode!==null)throw Error('Local startup failed '+log.split('\n').filter(x=>x.includes('Caused by:')).slice(-2).join(' '));
      return log.includes('Started LeadsRelayApplication')&&(await fetch(base+'/actuator/health').catch(()=>null))?.ok;
    },'Spring',120);
  };
  await boot();
  env.MARKETING_SALES_WORKSPACE=await until(()=>sql("select id from workspace where name='Atlas Retail'"),'fixture');
  app.kill();await once(app,'exit');
  // Only synthetic fixture setup in this transient container.
  sql("update workspace set automatic_routing=true,intake_team_id=(select id from team where workspace_id=workspace.id limit 1) where name='Atlas Retail';"+
    "insert into team_member(workspace_id,team_id,membership_id) select w.id,t.id,m.id from workspace w join team t on t.workspace_id=w.id join workspace_membership m on m.workspace_id=w.id and m.role='SALES_REPRESENTATIVE' where w.name='Atlas Retail'");
  env.APP_PLATFORM_DEMO='false';
  await boot();
  browser=await chromium.launch({channel:'chrome',headless:true});
  const setup=await browser.newContext();
  const workspaceId=env.MARKETING_SALES_WORKSPACE;
  const teamId=sql("select id from team where workspace_id=(select id from workspace where name='Atlas Retail')");
  for(const [route,data] of [
    ['/api/auth/login',{email:'owner@example.test',password}],
    ['/api/auth/workspace',{workspaceId}],
    ['/api/workspaces/'+workspaceId+'/routing/rules',{name:'Website rotation',version:0,priority:1,enabled:true,
      mode:'ALL',conditions:[],strategy:'ROUND_ROBIN',teamId,pool:[]}]
  ]){
    const response=await setup.request.post(base+route,{data});
    assert.ok(response.ok(),'Fixture setup failed '+route+' '+response.status());
  }
  await setup.close();
}
async function newPage(){
  page=await browser.newPage({viewport:{width:1440,height:960},reducedMotion:'reduce'});
  page.setDefaultTimeout(12000);
  page.on('console',m=>{if(m.type()==='error')console.error(m.text().split('\n')[0].slice(0,220));});
  page.on('pageerror',err=>errors.push(err.message.slice(0,160)));
  page.on('response',r=>{if(r.status()>=400)errors.push(r.status()+' '+new URL(r.url()).pathname);});
  await page.route('**/*',route=>{
    const u=new URL(route.request().url());
    if(u.origin!==base)return route.abort();
    if(u.pathname.startsWith('/api/'))return route.continue();
    const file=path.resolve(root,'.'+u.pathname);
    if(!file.startsWith(root+path.sep)&&file!==root)return route.abort();
    const target=[file,path.join(file,'index.html'),path.join(root,'app.html')].find(f=>fs.existsSync(f)&&fs.statSync(f).isFile());
    return route.fulfill({path:target});
  });
}
const button = name=>page.getByRole('button',{name,exact:true}).click();
const fill = (name,value)=>page.locator('[name="'+name+'"]:visible').fill(value);
const navigate = async route=>{await page.goto(base+route);await page.locator('h1').first().waitFor();};
const shot = async (name,fullPage=false)=>{
  await page.evaluate(()=>document.fonts.ready);
  await page.screenshot({path:path.join(output,name+'.png'),fullPage,animations:'disabled'});
};
async function login(alias){
  await newPage();await navigate('/login');
  await page.locator('#email').fill(alias+'@example.test');await page.locator('#password').fill(password);
  await button('Sign in');
}
async function checkWidths(route){
  await navigate(route);
  if(route==='/pricing')await page.locator('.plans').waitFor();
  for(const width of [360,390,430,768,1024,1366,1440,1920]){
    await page.setViewportSize({width,height:width<500?900:960});
    await page.evaluate(()=>document.fonts.ready);
    const excess=await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth);
    assert.ok(excess<=1,route+' at '+width+' overflow '+excess);
    if(route==='/'||width===390||width===1440)await shot((route.slice(1).replace('/','-')||'home')+'-'+width);
  }
  console.log('Widths passed',route);
}
async function publicPages(){
  await newPage();
  // One local production-build diagnostic. No throttling or third-party collection.
  await page.addInitScript(()=>{
    if(location.pathname!=='/')return;
    window.phase18Vitals={lcp:null,cls:0};
    new PerformanceObserver(list=>{
      for(const e of list.getEntries())window.phase18Vitals.lcp=Math.round(e.startTime);
    }).observe({type:'largest-contentful-paint',buffered:true});
    new PerformanceObserver(list=>{
      for(const e of list.getEntries())if(!e.hadRecentInput)window.phase18Vitals.cls+=e.value;
    }).observe({type:'layout-shift',buffered:true});
  });
  await navigate('/');
  await page.evaluate(()=>document.fonts.ready);await sleep(2500);
  console.log('Local 1440px homepage, LCP ms and layout shift sum',await page.evaluate(()=>window.phase18Vitals));
  for(const route of ['/','/product','/pricing','/contact','/book-demo','/solutions/real-estate','/integrations/whatsapp'])await checkWidths(route);
  await page.setViewportSize({width:1440,height:960});
  await navigate('/');
  await button('Product');await shot('navigation');await page.keyboard.press('Escape');
  await button('See How It Works');await page.getByRole('tab',{name:'Shared Inbox'}).focus();
  await page.keyboard.press('ArrowRight');
  await page.getByRole('tabpanel').getByText('Lead details').waitFor();
  await shot('showcase');
  await page.locator('footer').scrollIntoViewIfNeeded();await shot('footer');
  await page.setViewportSize({width:390,height:900});await button('Open navigation');await shot('drawer');await page.keyboard.press('Escape');
  await page.locator('.hero a').click();await page.locator('[name="business"]').waitFor();
  await navigate('/inbox');await page.waitForURL('**/login?**');
  await navigate('/not-a-page');await page.getByText('404',{exact:true}).waitFor();
  const urls=[...fs.readFileSync(path.join(root,'sitemap.xml'),'utf8').matchAll(/<loc>([^<]+)<\/loc>/g)];
  const titles=new Set();
  for(const [,url] of urls){
    const route=new URL(url).pathname;
    await navigate(route);
    assert.equal(new URL(await page.locator('link[rel=canonical]').getAttribute('href')).pathname,route);
    assert.ok((await page.locator('meta[name=description]').getAttribute('content')).length>0);
    assert.equal(await page.locator('h1').count(),1);
    titles.add(await page.title());
  }
  assert.ok(urls.length>=25);assert.equal(titles.size,urls.length);
  console.log('Canonical pages verified',urls.length);
  await navigate('/faq');
  await page.locator('a.skip').focus();await page.keyboard.press('Enter');
  assert.equal(await page.evaluate(()=>document.activeElement.id),'content');
  assert.equal(new URL(page.url()).pathname,'/faq');
  await page.locator('.questions summary').first().click();
  assert.equal(await page.locator('.questions details[open]').count(),1);
  await page.close();
}
async function platform(){
  await login('operator');await fill('password',password);await fill('code',otp());await button('Open platform');
  await page.waitForURL('**/platform/overview');await page.locator('.metrics').waitFor();await shot('platform');
  await page.locator('a[href="/platform/acquisition"]').click();await button('Configuration');
  await page.locator('[name=workspace]').selectOption({index:1});
  for(const name of ['Contact Service','Demo Service'])await page.getByLabel(name).selectOption({index:1});
  await shot('configuration');
  await page.locator('[name=analytics]').check();await fill('hours','24');await fill('reason','Isolated browser test');
  await button('Save configuration');await page.getByText('Configuration saved.').waitFor();
  console.log('Operator configuration saved');
  const operator=page;
  await newPage();
  await navigate('/pricing?utm_source=browser&utm_campaign=launch-test');
  await button('Allow analytics');await button('Annual');
  await page.locator('.comparison').evaluate(el=>el.scrollIntoView({block:'start'}));await shot('comparison');
  await page.setViewportSize({width:390,height:900});
  await page.locator('.comparison').evaluate(el=>el.scrollIntoView({block:'start'}));
  await shot('comparison-390');
  await page.locator('.comparison').focus();
  await page.keyboard.press('ArrowRight');
  await until(()=>page.locator('.comparison').evaluate(el=>el.scrollLeft>0),'keyboard comparison scroll');
  await page.setViewportSize({width:1440,height:960});
  await page.locator('.plans a[href^="/contact"]').click();
  await page.locator('[formcontrolname=plan] option[value="ENTERPRISE"]').waitFor({state:'attached'});
  assert.equal(await page.locator('[formcontrolname=plan]').inputValue(),'ENTERPRISE');
  for(const demo of [false,true]){
    if(demo)await navigate('/book-demo');
    for(const [k,v] of Object.entries({name:'Example Visitor',business:'Fictional team',email:'prospect@example.test',
      ...(demo?{date:new Date(Date.now()+86400000*3).toISOString().slice(0,10),time:'10:00'}:{})}))
      await page.locator('[formcontrolname='+k+']').fill(v);
    await page.locator('[formcontrolname=privacy]').check();await button(demo?'Request a Demo':'Send Enquiry');
    await page.getByText('Request received.').waitFor();
  }
  console.log('Enterprise and demonstration enquiries acknowledged');
  await navigate('/pricing');await button('Annual');
  await page.getByRole('link',{name:'Choose Starter'}).click();
  await page.locator('[name=business]').waitFor();await shot('registration');
  for(const [name,value] of Object.entries({business:'Sample Sales',industry:'Real Estate',country:'South Africa',contact:'office@example.test',phone:'+27820000001'}))await fill(name,value);
  await button('Save and continue');
  for(const [name,value] of Object.entries({first:'Taylor',last:'Example',email:'registration@example.test',mobile:'+27820000002',password,confirmation:password}))await fill(name,value);
  for(const n of ['terms','privacy'])await page.locator('[name='+n+']').check();
  await button('Save and continue');
  console.log('Registration submitted');
  const message=await until(async()=>(await (await fetch(mailbox+'messages')).json()).messages.find(m=>m.Subject.includes('Verify your email')),'Mailpit');
  await until(async()=>(await (await fetch(mailbox+'messages')).json()).messages.filter(m=>m.Subject.endsWith('We received your request')).length===2,'both acknowledgements');
  const body=await (await fetch(mailbox+'message/'+message.ID)).json();
  const token=body.Text.match(/\/verify#([\w-]+)/)[1];
  await page.close();await newPage();
  await navigate('/verify#'+token);await fill('password',password);await button('Verify email');
  await page.getByLabel('Service',{exact:true}).first().fill('Viewings');await button('Save and continue');
  await button('Skip for now');await page.getByText('WhatsApp Business',{exact:true}).first().waitFor();
  await button('Skip for now');await button('Launch Workspace');await page.waitForURL('**/dashboard');
  await navigate('/billing');await page.getByText(/Registration preference/).waitFor();await shot('billing');
  await button('Review Starter');await button('Confirm selection');await button('Pay now');await button('Approved');
  await page.getByText(/Sandbox event processed/).waitFor();
  console.log('Local sandbox payment approved');
  assert.equal(sql("select attribution#>>'{first,source}' from registration where email='registration@example.test'"),'browser');
  await until(()=>sql("select count(*) from marketing_enquiry where status='PROCESSED' and task_id is not null")==='2','CRM tasks',90);
  assert.equal(sql("select count(distinct lead_id) from marketing_enquiry"),'1');
  await page.close();page=operator;await button('Overview');await page.getByText('Conversion funnel').waitFor();await shot('acquisition');
  await button('Demo requests');await button('Fictional team');
  await page.getByText(/Follow-up created/).waitFor();
  await page.getByText(/First visit.*browser/).waitFor();await shot('enquiry');
  await page.close();await login('rep');await page.waitForURL('**/dashboard');await page.locator('h1').first().waitFor();await page.locator('.skeleton').first().waitFor({state:'hidden'});await shot('dashboard');
  await navigate('/pricing');await page.getByRole('link',{name:'Open Dashboard'}).click();await page.waitForURL('**/dashboard');
  await newPage();await navigate('/pricing');await button('Annual');
  await page.getByRole('link',{name:'Choose Starter'}).click();
  await page.getByRole('link',{name:'Sign in to add a business'}).click();
  await page.locator('#email').fill('owner@example.test');await page.locator('#password').fill(password);
  await button('Sign in');await page.waitForURL('**/register?**');
  await page.getByText(/Selected STARTER.*ANNUAL/).waitFor();
  console.log('CRM, attribution, registration, onboarding, billing, platform and workspace passed');
}
(async()=>{
  try{
    await start();await publicPages();await platform();
    assert.deepEqual(errors,[]);console.log('Phase 18 browser checks passed');
  }catch(error){
    console.error(String(error).split('\n').slice(0,4).join(' '),errors.slice(0,6));
    if(page&&!page.isClosed())console.error('Last page',new URL(page.url()).pathname,await page.locator('[role=alert]').allTextContents());
    process.exitCode=1;
  }finally{
    await browser?.close();if(app&&app.exitCode===null)app.kill();
    for(const container of [db,mail])if(container)docker('stop','-t','1',container);
  }
})();
