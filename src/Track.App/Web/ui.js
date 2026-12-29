'use strict';

(() => {
  const $ = id => document.getElementById(id);
  const show = (id,visible=true) => {$(id).hidden=!visible;};
  const text = (id,value) => {$(id).textContent=value;};
  const pressed = (button,value) => button.setAttribute('aria-pressed',String(value));
  const node = (tag,caption='',css='') => {
    const el=document.createElement(tag);el.className=css;el.textContent=caption;return el;
  };
  const fmt=(n,d=1)=>Number.isFinite(n)?String(+n.toFixed(d)):'—';
  function clock(value,pad=false){
    if(!Number.isFinite(value)||value<0)return '—';
    const t=Math.round(value), mm=Math.floor(t/60),ss=t%60;
    return (mm>=60?Math.floor(mm/60)+':':'')+String(mm%60).padStart(mm>=60||pad?2:1,'0')+':'+String(ss).padStart(2,'0');
  }
  function seconds(value){
    const s=String(value).trim().replaceAll('：',':');
    if(/^\d+(\.\d+)?$/.test(s))return Number(s)*60;
    if(!/^\d+:[0-5]?\d(:[0-5]?\d)?$/.test(s))return 0;
    return s.split(':').reduce((total,num)=>total*60+Number(num),0);
  }
  const positive = value=>/^\d+(\.\d+)?$/.test(value.trim())?Number(value):0;
  const icon=trackIcons;
  const labels={pace:'配速',distance:'距离',duration:'时长'};
  const derivedFields={paceTime:'distance',paceDistance:'duration',distanceTime:'pace'};

  const bridge=window.chrome?.webview;
  let serial=0;
  const pending=new Map();
  function rpc(op,data={}){
    if(!bridge)return Promise.reject(new Error('请从 TrackLab.exe 启动本程序。'));
    return new Promise((resolve,reject)=>{
      const id=++serial;
      pending.set(id,{resolve,reject});
      try{bridge.postMessage({id,op,data});}catch(err){pending.delete(id);reject(err);}
    });
  }
  bridge?.addEventListener('message',e=>{
    const obj=e.data;
    if(obj.event==='progress'){progress(obj.data);return;}
    const req=pending.get(obj.id);
    if(!req)return;
    pending.delete(obj.id);
    if(obj.ok)req.resolve(obj.data);else req.reject(new Error(obj.error||'操作失败。'));
  });
  const baseSettings=()=>({mode:'steady',pair:'paceDistance',pace:360,distance:400,duration:144,
    segments:[{distance:200,pace:390},{distance:200,pace:330}]});
  const empty=()=>({name:'新建测试',demo:false,area:[],points:[],extra:[],roads:null,seconds:null,settings:baseSettings()});
  let project=empty(), device='preview', dirty=false, pendingClose;
  let check=null,plan=null,edit=null,viewRoads=false,revision=0,paramTimer;
  let active='idle',lastProgress=null, busy=true,requested=false;
  let undo=[], redo=[];
  const playing=()=>['running','paused','disconnected'].includes(active);
  const locked=()=>busy||playing()||requested||!!edit;
  const geom=p=>({area:p.area,points:p.points,seconds:p.seconds,extra:p.extra,roads:p.roads});
  const trimStack=stack=>{if(stack.length>32)stack.shift();};
  let timer;
  function note(msg,warning=false){
    text('statusMsg',msg);$('statusMsg').title=msg;
    $('statusMsg').parentNode.classList.toggle('warn',warning);
  }
  function flash(msg){
    if(!msg)return;
    text('flash',msg);show('flash');clearTimeout(timer);
    timer=setTimeout(()=>show('flash',false),3900);
  }
  function error(err){
    const msg=err?.message||String(err);flash(msg);note(msg,true);
  }
  function setDirty(value){
    dirty=value; show('dirty',value);syncDirty();
  }
  function syncDirty(){
    const value=dirty||playing()||!!edit;
    if(value===pendingClose)return;
    pendingClose=value;bridge?.postMessage({id:0,op:'dirty',data:{dirty:value}});
  }
  function actions(){
    const block=locked();
    document.querySelectorAll('[data-lock]').forEach(el=>el.disabled=block);
    $('deviceTop').disabled=block;
    $('undo').disabled=requested||playing()||busy||!(edit?edit.undo:undo).length;
    $('redo').disabled=requested||playing()||busy||!(edit?edit.redo:redo).length;
    $('report').disabled=busy||requested||!lastProgress||!!edit;
    $('start').disabled=busy||requested||!!edit||(!playing()&&!plan);
    $('stop').disabled=busy||requested||!playing();
    $('finish').disabled=busy||!edit||(edit.type==='area'?edit.points.length<3:edit.points.length<2);
    $('openLine').disabled=busy||!edit||edit.points.length<2;
    $('cancelEdit').disabled=busy;
    $('pair').disabled=block;
    const s=project.settings;
    for(const name in labels){
      const derived=derivedFields[s.pair]===name||s.mode==='original';
      $(name).disabled=derived||block;
      $(name).closest('label').classList.toggle('derived',derived);
    }
    const key=active==='running'?'pause':'play';
    const caption={running:'暂停',paused:'继续',disconnected:'重新连接'}[active]||
      (device==='preview'?'开始预览':'开始回放');
    $('start').replaceChildren(icon(key),node('span',caption));
    syncDirty();
  }
  async function run(work){
    if(busy)return;
    busy=true;actions();
    try{return await work();}
    catch(e){error(e);}
    finally{busy=false;actions();}
  }

  // The shell owns all file access. Modal text and file names are inserted as text nodes.
  function dialog(title,description,{choices=[],ok='',inputs=[],cancel='取消',validate}={}){
    return new Promise(resolve=>{
      const box=$('modal'),wrap=$('modalBody'),foot=$('modalActions');
      text('modalTitle',title);wrap.replaceChildren();foot.replaceChildren();
      if(description)wrap.append(node('p',description));
      let value=null;
      const finish=result=>{value=result;box.close();};
      box.onclose=()=>resolve(value);
      $('dismiss').onclick=()=>finish(null);
      for(const c of choices){
        const btn=node('button','',c.chosen?'chosen':'');
        btn.append(icon(c.icon||'map'),node('span',c.title));
        if(c.chosen)btn.append(icon('checkmark'));
        btn.onclick=()=>finish(c.value);btn.disabled=!!c.disabled;wrap.append(btn);
      }
      const fields=inputs.map(item=>{
        const label=node('label',item.caption),input=node('input');
        input.value=item.value??'';input.placeholder=item.placeholder||'';
        input.maxLength=item.length||100;label.append(input);wrap.append(label);return input;
      });
      const problem=node('p','','problem');wrap.append(problem);
      const close=node('button',cancel);close.onclick=()=>finish(null);foot.append(close);
      if(ok){
        const yes=node('button',ok,'primary');
        yes.onclick=()=>{
          const vals=fields.map(i=>i.value.trim());
          const message=validate?.(vals);
          if(message){problem.textContent=message;return;}
          finish(fields.length?vals:true);
        };
        fields.forEach(input=>input.onkeydown=e=>{if(e.key==='Enter')yes.click();});
        foot.append(yes);
      }
      box.showModal();fields[0]?.select();
    });
  }
  const confirmDiscard=()=>!dirty||dialog('切换项目','未保存的改动将丢失。先取消并保存，或直接切换。',{ok:'继续切换'});

  const view=createWorkspaceMap({
    onPoint:p=>{if(edit&&!edit.nodes&&edit.type!=='detour'&&!busy)modify([...edit.points,p]);},
    onNode:(i,p)=>{if(edit&&!busy)modify(edit.points.with(i,p));},
    onRemove:i=>{if(edit&&!busy)modify(edit.points.toSpliced(i,1));},
    onInsert:p=>{
      if(!edit||!edit.nodes||busy)return;
      const arr=edit.points;
      let nearest=Infinity,at=arr.length;
      const xy=ll=>view.map.latLngToLayerPoint(view.ll(ll));
      for(let i=1;i<arr.length+(edit.closed?1:0);i++){
        const d=L.LineUtil.pointToSegmentDistance(xy(p),xy(arr[i-1]),xy(arr[i%arr.length]));
        if(d<nearest){at=i;nearest=d;}
      }
      modify(arr.toSpliced(at,0,p));
    },
    onTileError:()=>note('在线底图暂不可用。仍可使用本地路网、路线和坐标定位。',true)
  });
  function fit(){
    const all=[...project.area,...project.points,...project.extra.flat()];
    if(!all.length&&project.roads){
      const bounds=L.latLngBounds([]);
      for(const w of project.roads.ways)for(const p of w.points)bounds.extend(view.ll(p));
      if(bounds.isValid())all.push({lat:bounds.getSouth(),lon:bounds.getWest()},{lat:bounds.getNorth(),lon:bounds.getEast()});
    }
    view.fit(all);
  }
  function redraw(){
    pressed($('layers'),viewRoads);
    show('hazard',!!check?.outside?.length);
    show('networkLegend',viewRoads&&!!project.roads?.ways.length);
    show('extraLegend',!!project.extra.length);
    const p={...project};
    if(edit?.nodes){
      if(edit.type==='area')p.area=[];
      if(edit.type==='draw')p.points=[];
      if(edit.type==='extra')p.extra=p.extra.filter((_,i)=>i!==edit.index);
    }
    view.drawProject(p,check,viewRoads,plan,!!edit||playing());
    view.drawDraft(edit);
  }
  view.map.on('moveend',()=>{if(edit)view.drawDraft(edit);});
  function overlay(){
    show('drawPanel',!!edit);
    if(!edit){redraw();actions();return;}
    const title=edit.type==='detour'?'绕行方案':(edit.nodes?'调整':'')+
      ({area:'区域边界',draw:'规划路线',extra:'路网补线'})[edit.type];
    const n=edit.points.length;
    text('drawTitle',title+(edit.type==='detour'?'':' · '+n+' 点'));
    text('drawInfo',edit.detail||(edit.nodes?'拖动调整，点线加点，右键删点':'点击地图加点，右键删点'));
    text('finish',edit.type==='detour'?'采用绕行':edit.type==='draw'?'闭合路线':'完成');
    show('openLine',edit.type==='draw');
    redraw();actions();
  }
  function modify(pts){
    edit.undo.push(edit.points);trimStack(edit.undo);edit.redo=[];
    edit.points=pts;overlay();
  }
  function begin(type,index=-1,nodes=false){
    let pts=nodes?(type==='area'?project.area:type==='draw'?project.points:project.extra[index]):[];
    const closed=type==='area'||(type==='draw'&&nodes&&pts.length>2&&
      pts[0].lat===pts.at(-1).lat&&pts[0].lon===pts.at(-1).lon);
    if(closed&&pts.length>1&&pts[0].lat===pts.at(-1).lat&&pts[0].lon===pts.at(-1).lon)
      pts=pts.slice(0,-1);
    edit={type,index,nodes,closed,points:pts,undo:[],redo:[]};
    view.position(null);show('locationLegend',false);
    show('flash',false);overlay();
  }
  function history(back){
    if(playing()||busy)return;
    const from=edit?(back?edit.undo:edit.redo):(back?undo:redo);
    const to=edit?(back?edit.redo:edit.undo):(back?redo:undo);
    if(!from.length)return;
    if(edit){to.push(edit.points);edit.points=from.pop();overlay();return;}
    to.push(geom(project));Object.assign(project,from.pop());
    setDirty(true);geometryChanged();
  }
  function commit(change,move=false){
    undo.push(geom(project));trimStack(undo);redo=[];
    Object.assign(project,change);edit=null;show('drawPanel',false);
    setDirty(true);geometryChanged(move);
  }
  async function finish(open){
    if(!edit)return;
    const {type,index,points}=edit;
    if(type==='area'){
      const test=await rpc('check',{project:{...project,area:points,points:[points[0],points[1]]}});
      if(!test.valid)throw Error(test.message);
      commit({area:points});
    }else if(type==='extra'){
      const test=await rpc('check',{project:{...thinProject(),points}});
      if(!test.valid)throw Error(test.message||'补线需位于测试区域内。');
      const extra=project.extra.slice();if(index<0)extra.push(points);else extra[index]=points;
      viewRoads=true;commit({extra});
    }else{
      const out=points.slice();
      if(!open&&type==='draw'&&out.length>1&&(out[0].lat!==out.at(-1).lat||out[0].lon!==out.at(-1).lon))
        out.push(out[0]);
      commit({points:out,seconds:null});
      if(project.settings.mode==='original')flash('路线已修改，请改用自定义配速。');
    }
  }
  async function editNodes(){
    const choices=[
      {title:'区域边界',value:'area',icon:'area',disabled:!project.area.length},
      {title:'规划路线',value:'draw',icon:'pencil',disabled:!project.points.length}
    ];
    project.extra.forEach((pts,i)=>choices.push({title:'补线 '+(i+1)+' · '+pts.length+' 点',value:i,icon:'network'}));
    const c=await dialog('编辑节点','拖动节点调整位置，点击线段增加节点，右键删除节点。修改路线后需要重新计时。',{choices});
    if(c!==null)begin(typeof c==='number'?'extra':c,typeof c==='number'?c:-1,true);
  }
  async function offerDetour(){
    if(!check?.outside.length||edit||playing())return;
    const expected=revision;
    const points=await rpc('detour',{project});
    if(expected!==revision||edit)return;
    const candidate={...project,points,seconds:null};
    const result=await rpc('check',{project:candidate});
    if(expected!==revision||edit)return;
    if(!result.valid)throw Error(result.message||'该绕行方案无法通过边界检查。');
    const eta=project.settings.mode==='original'?'需要重新计时':
      '预计 '+clock(result.length*project.settings.pace/1000);
    edit={type:'detour',points,undo:[],redo:[],detail:fmt(check.length)+' → '+fmt(result.length)+' 米 · '+eta};
    view.fit([...project.area,...points]);overlay();
  }
  function info(kind,title,description){
    $('checkBox').className='checkBox '+kind;
    $('checkBox').firstElementChild.firstElementChild.replaceWith(icon(kind==='bad'?'warn':kind==='neutral'?'info':'check'));
    text('checkTitle',title);text('checkText',description);
    show('detour',!!check?.outside?.length);show('addRoad',!!check?.outside?.length);
    show('fixMode',kind==='bad'&&project.settings.mode==='original');
  }
  function clearPlayback(){
    active='idle';document.body.dataset.state=active;
    $('progress').value=0;text('elapsed','00:00');text('meterStats','');
    text('runState',device==='preview'?'等待预览':'等待回放');
    view.position(null);show('locationLegend',false);
  }
  function renderParams(){
    const s=project.settings;
    document.querySelectorAll('[data-mode]').forEach(btn=>pressed(btn,s.mode===btn.dataset.mode));
    show('steady',s.mode==='steady');
    show('fixedParams',s.mode!=='segments');
    show('segmentPanel',s.mode==='segments');
    $('pair').value=s.pair;
    $('distance').value=fmt(s.distance,3);$('duration').value=clock(s.duration);$('pace').value=clock(s.pace);
    $('segmentRows').replaceChildren();
    s.segments.forEach((leg,i)=>{
      const row=node('div','','segmentRow'),d=node('input'),p=node('input'),del=node('button');
      d.value=fmt(leg.distance,3);p.value=clock(leg.pace);
      d.inputMode='decimal';d.maxLength=11;p.maxLength=6;
      d.setAttribute('aria-label','第 '+(i+1)+' 段距离');p.setAttribute('aria-label','第 '+(i+1)+' 段配速');
      del.className='square';del.title='删除第 '+(i+1)+' 段';del.append(icon('x'));
      [d,p,del].forEach(e=>e.dataset.lock='');
      const updateLeg=()=>{
        leg.distance=positive(d.value);leg.pace=seconds(p.value);
        d.setAttribute('aria-invalid',String(!leg.distance));
        p.setAttribute('aria-invalid',String(leg.pace<180||leg.pace>720));
        changed();
      };
      d.oninput=updateLeg;p.oninput=updateLeg;
      del.onclick=()=>{s.segments.splice(i,1);renderParams();changed();};
      row.append(node('span',String(i+1)),d,p,del);$('segmentRows').append(row);
    });
    previewFields();actions();
  }
  function previewFields(){
    const s=project.settings;
    if(s.mode==='original'){
      text('paramTip','保留文件的原始节奏与停顿。改道或修改节点后需重新计时。');
      for(const key in labels)$(key).value='—';
    }else if(s.mode==='steady'){
      const key=derivedFields[s.pair];
      const v=key==='pace'?s.duration*1000/s.distance:key==='distance'?s.duration*1000/s.pace:s.distance*s.pace/1000;
      s[key]=Number.isFinite(v)&&v>0?v:0;
      $(key).value=s[key]?(key==='distance'?fmt(v,3):clock(v)):'—';
      for(const f in labels)$(f).setAttribute('aria-invalid',String(f!==key&&(!s[f]||(f==='pace'&&(s.pace<180||s.pace>720)))));
      text('paramTip','配速 3:00–12:00 / 公里，填分:秒或分钟。');
    }else{
      const d=s.segments.reduce((n,l)=>n+l.distance,0);
      const t=s.segments.reduce((n,l)=>n+l.distance*l.pace/1000,0);
      text('sumSegments',fmt(d,2)+' 米 · '+clock(t)+' · 均速 '+(d?clock(1000*t/d):'—')+' / 公里');
      text('paramTip','每段配速 3:00–12:00。可从分段合计设置全程目标。');
    }
  }
  function showStats(){
    const loop=!!check?.closed;
    text('lapLabel',loop?'单圈长度':'路线长度');
    text('lapValue',check?.length?fmt(check.length)+' 米':'—');
    text('lapsLabel',loop?'预计圈数':'回放距离');
    text('lapsValue',plan?loop?fmt(plan.laps,2)+' 圈':fmt(plan.distance)+' 米':'—');
    text('total',plan?clock(plan.duration,true):'--:--');
  }
  function changed(){
    setDirty(true);clearPlayback();previewFields();
    clearTimeout(paramTimer);plan=null;showStats();actions();
    const seq=++revision;paramTimer=setTimeout(()=>validate(seq,!check),160);
  }
  function geometryChanged(move=false){
    clearTimeout(paramTimer);clearPlayback();check=null;plan=null;
    showStats();actions();redraw();if(move)fit();
    return validate(++revision,true,true);
  }
  const thinProject=()=>({...project,roads:null,extra:[]});
  async function validate(seq,recheck,suggest=false){
    let result;
    try{
      if(recheck){
        const outcome=await rpc('check',{project:thinProject()});
        if(seq!==revision)return;
        check=outcome;showStats();redraw();
      }
      if(!check?.valid){
        const msg=check?.message||'请检查区域和路线。';
        info(project.area.length&&project.points.length?'bad':'neutral',
          !project.area.length?'先圈定测试区域':project.points.length?'路线待调整':'等待设置路线',msg);
        note(msg,true);
        if(suggest&&check?.outside.length&&((project.roads?.ways?.length||0)+project.extra.length)>0){
          try{await offerDetour();}catch(e){note(e.message,true);}
        }
        return;
      }
      const s=project.settings;
      if(s.mode==='segments'&&(!s.segments.length||s.segments.some(x=>x.distance<=0||x.pace<180||x.pace>720)))
        throw Error('请填写各段距离，配速须在 3:00 到 12:00 之间。');
      result=await rpc('plan',{project:thinProject()});
      if(seq!==revision)return;
      plan=result;
      if(s.mode==='original'){
        $('distance').value=fmt(plan.distance);$('pace').value=clock(plan.pace);$('duration').value=clock(plan.duration);
      }
      const detail=(check.closed?'闭合环线':'单程路线')+' · '+fmt(plan.distance)+' 米，预计 '+clock(plan.duration)+'。';
      info(plan.warning?'bad':'',plan.warning?'原速超出测试范围':'全程在指定区域内',plan.warning||detail);
      note(plan.warning||(device==='preview'?'本地预览不会发送位置。可在右上角选择测试设备。':'将回放到所选模拟器，请确认处于测试环境。'),!!plan.warning);
    }catch(e){
      if(seq!==revision)return;
      plan=null;info('bad','请检查测试设置',e.message);note(e.message,true);
    }finally{
      if(seq===revision){showStats();redraw();actions();}
    }
  }

  function load(value){
    const s=value.settings||{};
    project={...empty(),...value,settings:{...baseSettings(),...s}};
    viewRoads=!project.demo&&!!project.roads;edit=null;undo=[];redo=[];
    setDirty(false);text('projectName',project.name);
    show('drawPanel',false);show('locate',!project.demo);
    pressed($('demo'),project.demo);pressed($('online'),!project.demo);
    text('credit',project.demo?'虚构场地 · 离线示例':'WGS-84 · 在线底图');
    renderParams();return geometryChanged(true);
  }

  function progress(value){
    if(!value||value.state==='idle')return;
    const old=active;
    active=value.state;lastProgress=value;
    document.body.dataset.state=active;
    text('runState',({running:device==='preview'?'预览中':'回放中',paused:'已暂停',stopped:'已停止',completed:'已完成',disconnected:'连接中断'})[active]);
    text('elapsed',clock(value.elapsed,true));text('total',clock(value.duration,true));
    text('meterStats',fmt(value.distance)+' / '+fmt(value.totalDistance)+' 米 · '+(value.pace?clock(value.pace)+' / 公里':'停留'));
    $('progress').value=value.duration?Math.min(1,value.elapsed/value.duration):0;
    $('deviceTop').classList.toggle('isLost',active==='disconnected');
    show('locationLegend',!!value.position);view.position(value.position);
    if(old!==active){actions();redraw();note(value.message,active==='disconnected');}
  }
  async function send(command){
    if(requested||busy)return;
    requested=true;actions();
    try{
      if(command==='start'&&device!=='preview'){
        const allowed=await dialog('确认回放到模拟器',
          '设备 '+device+'\n'+fmt(plan.distance)+' 米 · '+clock(plan.duration)+'，每公里 '+clock(plan.pace)+'。\n模拟位置可被这台虚拟设备上的其他应用读取。请仅在授权测试环境使用。',{ok:'开始回放'});
        if(!allowed)return;
      }
      progress(await rpc(command,command==='start'?{project:thinProject(),device}:{}));
    }catch(e){error(e);}
    finally{requested=false;actions();}
  }
  $('start').onclick=()=>send(active==='running'?'pause':playing()?'resume':'start');
  $('stop').onclick=()=>send('stop');
  $('deviceTop').onclick=()=>run(async()=>{
    let devices=[],msg='';
    try{devices=await rpc('devices');}catch(e){msg=e.message;}
    const choices=[{title:'本地预览',value:'preview',icon:'display',chosen:device==='preview'},
      ...devices.map(d=>({title:d.name,value:d.id,chosen:device===d.id,icon:'phone'}))];
    const selection=await dialog('回放设备',msg||(devices.length?
      '确认使用独立的安卓测试环境。更换设备不会修改路线。':
      '暂未发现本机安卓模拟器。可先本地预览，或检查 Android SDK 与模拟器后重新打开设备列表。'),{choices});
    if(selection!==null){
      device=selection;text('deviceTitle',device==='preview'?'本地预览':device);
      $('deviceTop').title=choices.find(c=>c.value===device).title;
      $('deviceTop').classList.remove('isLost');
      clearPlayback();note(device==='preview'?'已选择本地预览。':'已选择 '+device+'，回放前将再次确认。');
    }
  });
  $('undo').onclick=()=>history(true);$('redo').onclick=()=>history(false);
  $('fit').onclick=fit;$('zoomIn').onclick=()=>view.map.zoomIn(.5);$('zoomOut').onclick=()=>view.map.zoomOut(.5);
  $('layers').onclick=()=>{
    viewRoads=!viewRoads;redraw();
    if(viewRoads&&!project.roads?.ways?.length)flash('尚未导入路网，请在「路网」中选择 .osm 文件。');
  };
  $('area').onclick=()=>begin('area');$('draw').onclick=()=>begin('draw');
  $('editRoute').onclick=$('edit').onclick=()=>run(editNodes);
  $('openLine').onclick=()=>run(()=>finish(true));
  $('finish').onclick=()=>run(()=>finish(false));
  $('cancelEdit').onclick=()=>{edit=null;overlay();};
  $('detour').onclick=()=>run(offerDetour);$('addRoad').onclick=()=>begin('extra');
  $('generate').onclick=()=>run(async()=>{
    const points=await rpc('generate',{project});
    commit({points,seconds:null},true);
  });
  $('project').onclick=()=>run(async()=>{
    const r=await dialog('项目名称','',{inputs:[{caption:'名称',value:project.name,length:64}],ok:'确定',
      validate:([v])=>!v?'请填写名称。':''});
    if(r){project.name=r[0];text('projectName',r[0]);setDirty(true);}
  });
  $('open').onclick=()=>run(async()=>{if(await confirmDiscard()){const p=await rpc('open');if(p)await load(p);}});
  $('save').onclick=()=>run(async()=>{
    const path=await rpc('save',{project});
    if(path){setDirty(false);flash('项目已保存');note('已保存到 '+path);}
  });
  $('report').onclick=()=>run(async()=>{
    const path=await rpc('report');if(path)flash('已导出控制端回放摘要。');
  });
  $('demo').onclick=()=>run(async()=>{if(await confirmDiscard())await load(await rpc('demo'));});
  $('online').onclick=()=>run(async()=>{
    if(project.demo&&await confirmDiscard())await load(empty());
  });
  $('locate').onclick=()=>run(async()=>{
    const center=view.map.getCenter();
    const r=await dialog('坐标定位','以 WGS-84 十进制度定位地图中心。',{
      inputs:[{caption:'纬度',value:fmt(center.lat,6)},{caption:'经度',value:fmt(center.lng,6)}],
      validate:([y,x])=>!x||!y||!(Math.abs(+x)<=180&&Math.abs(+y)<=85)?'纬度范围为 ±85，经度范围为 ±180。':'',ok:'定位'});
    if(r)view.map.setView(r.map(Number),18);
  });
  $('roads').onclick=()=>run(async()=>{
    const choices=[{title:'手动补线',icon:'pencil',value:'manual'},
      {title:'载入本地路网 .osm / .xml',icon:'folder',value:'open'},
      {title:'打开 OpenStreetMap 导出页',icon:'network',value:'export',disabled:project.demo}];
    if(project.extra.length)choices.push({title:'清除补线',value:'clear',icon:'x'});
    const r=await dialog('步行路网',
      '自动生成和绕行需要路网。选择小范围区域后，可从浏览器导出 .osm 文件并在本机载入。\n'+
       (project.roads?'当前 '+project.roads.ways.length+' 条道路':'未载入路网')+' · '+project.extra.length+' 条补线',{choices});
    if(r==='manual')begin('extra');
    if(r==='open'){
      const roads=await rpc('osm');if(!roads)return;
      if(project.demo){
        if(!await confirmDiscard())return;
        await load({...empty(),roads});setDirty(true);
      }else{viewRoads=true;commit({roads},!project.area.length);}
      flash('已载入 '+roads.ways.length+' 条道路。');
    }
    if(r==='export'){
      const bounds=view.bounds(project.area);
      if(bounds.east-bounds.west>0.2||bounds.north-bounds.south>0.2)
        throw Error('请放大地图或先圈定一个较小的区域。');
      await rpc('export',{bounds});
    }
    if(r==='clear')commit({extra:[]});
  });
  $('import').onclick=()=>run(async()=>{
    const segments=await rpc('import');
    if(!segments?.length)return;
    const selected=segments.length===1?0:await dialog('选择连续路段','文件含有多段轨迹，分开载入可避免跨段跳点。',{
      choices:segments.map((s,i)=>({title:s.name+' · '+s.points.length+' 点'+(s.seconds?' · 有时间':''),
        value:i,icon:'import'}))});
    if(selected===null)return;
    const {points,seconds:times,name}=segments[selected];
    const outsideDemo=project.demo&&points.some(p=>Math.abs(p.lat)>.002||Math.abs(p.lon)>.003);
    if(outsideDemo){
      if(!await dialog('在在线地图上查看','路线不在离线示例场地范围内。将新建项目，在 OpenStreetMap 上查看路线。'+
        (dirty?'请先保存当前项目，或继续并放弃当前改动。':''),{ok:'切换并导入'}))return;
      await load({...empty(),name:name||'导入路线',points,seconds:times});setDirty(true);
    }else commit({points,seconds:times},true);
    flash(times?'路线带有时间记录，可选择「文件原速」。':'已载入路线。请选择匀速或分段计时。');
  });
  function mode(value){
    project.settings.mode=value;
    renderParams();changed();
  }
  $('pair').onchange=()=>{project.settings.pair=$('pair').value;renderParams();changed();};
  $('modes').querySelectorAll('button').forEach(btn=>btn.onclick=()=>mode(btn.dataset.mode));
  $('fixMode').onclick=()=>mode('steady');
  $('reset').onclick=()=>{project.settings=baseSettings();renderParams();changed();};
  for(const key in labels){
    $(key).oninput=()=>{
      const field=$(key);
      project.settings[key]=key==='distance'?positive(field.value):seconds(field.value);changed();
    };
    $(key).onblur=()=>{
      const v=project.settings[key];
      if(v>0)$(key).value=key==='distance'?fmt(v,3):clock(v);
    };
  }
  $('addSegment').onclick=()=>{
    project.settings.segments.push({distance:200,pace:360});renderParams();changed();
    $('segmentRows').lastElementChild.querySelector('input').select();
  };
  const match=node('button','采用分段合计为全程目标','link');
  match.dataset.lock='';
  $('sumSegments').after(match);
  match.onclick=()=>{
    const s=project.settings;
    const distance=s.segments.reduce((n,l)=>n+l.distance,0);
    const duration=s.segments.reduce((n,l)=>n+l.distance*l.pace/1000,0);
    if(!distance||!duration)return flash('请先填写有效的分段数据。');
    s.distance=distance;s.duration=duration;s.pace=duration*1000/distance;
    renderParams();changed();flash('已按分段合计更新全程目标。');
  };
  document.addEventListener('keydown',e=>{
    if($('modal').open||busy||requested||e.altKey)return;
    const isField=['INPUT','SELECT','TEXTAREA'].includes(e.target.tagName);
    if(e.key==='Escape'&&edit){$('cancelEdit').click();return;}
    if(e.key==='Enter'&&edit&&!isField){$('finish').click();return;}
    const key=e.key.toLowerCase();
    const id=e.ctrlKey?({o:'open',s:'save',z:isField?null:'undo',y:isField?null:'redo'})[key]:
      !isField&&key==='f'?'fit':null;
    if(id){e.preventDefault();$(id).click();}
  });
  async function init(){
    actions();
    try{
      const meta=await rpc('ready');text('version','TrackLab '+meta.version);
      await load(await rpc('demo'));
      const state=await rpc('status');
      if(state?.state&&state.state!=='idle'){
        device=state.device;text('deviceTitle',device==='preview'?'本地预览':device);progress(state);
      }
      busy=false;actions();
    }catch(e){error(e);info('bad','无法初始化',e.message);}
  }
  init();
})();
