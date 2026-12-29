'use strict';

// Coordinates used by TrackLab are {lat,lon}; Leaflet uses {lat,lng}.
function createWorkspaceMap({onPoint, onNode, onInsert, onRemove, onTileError}) {
  const ll = p => [p.lat, p.lon];
  const point = ({lat, lng}) => ({lat,lon:lng});
  const map = L.map('map', {
    zoomControl:false, doubleClickZoom:false, preferCanvas:true,
    zoomSnap:0.1, zoomDelta:0.5, maxZoom:22, minZoom:3,
    maxBounds:[[-85,-180],[85,180]], maxBoundsViscosity:1
  }).setView([0,0],18);
  map.attributionControl.setPrefix(false);
  L.control.scale({maxWidth:95, metric:true, imperial:false}).addTo(map);
  const layer = () => L.layerGroup().addTo(map);
  const lines=layer(), network=layer(), draft=layer(), decorations=layer(), handles=layer();
  const surface=L.canvas({padding:0.3}).addTo(map);
  const line=(coords,style,group=lines)=> L.polyline(coords.map(ll),{
    color:'#007964',weight:4.5,lineJoin:'round',lineCap:'round',interactive:false,...style
  }).addTo(group);
  const pin=(p,html,css,size,group=decorations,options={})=> L.marker(ll(p),{
    icon:L.divIcon({className:css,html,iconSize:size}),
    interactive:false,keyboard:false,...options
  }).addTo(group);

  // An original offline schematic. Its field, lanes and roads are in the same
  // local metre frame as Example.Stadium(), never fetched from a map server.
  const scene=document.createElementNS('http://www.w3.org/2000/svg','svg');
  scene.setAttribute('viewBox','-260 -180 520 360');
  scene.setAttribute('preserveAspectRatio','none');
  const tree=(x,y,r)=>'<g transform="translate('+x+' '+y+')"><circle cx="1" cy="1" r="'+r+'" fill="#b5cdbc"/><circle r="'+r+'" fill="#97c4a1"/><circle cx="-.6" cy="-.6" r="'+(r*.77)+'" fill="#a3cdad"/></g>';
  const lanes=[0,1,2,3,4,5].map(i=>{
    const r=35.6+1.19*i;
    return '<rect x="'+(-42-r)+'" y="'+(-r)+'" width="'+(84+r*2)+'" height="'+(r*2)+'" rx="'+r+'"/>';
  }).join('');
  const trees=Array.from({length:33},(_,i)=>tree(-120+7.5*i,-62,2.3+i%3*.34)+tree(-120+7.5*i,62,2.5+i%4*.22)).join('')
    +Array.from({length:13},(_,i)=>tree(-103,-48+8*i,2.6+i%3*.31)+tree(103,-48+8*i,2.4+i%3*.3)).join('');
  scene.innerHTML='<defs><pattern id="grass" width="16" height="12" patternUnits="userSpaceOnUse"><rect width="16" height="12" fill="#a8d5ab"/><rect width="8" height="12" fill="#b2dab3"/></pattern></defs>'
    +'<rect x="-260" y="-180" width="520" height="360" fill="#e7eee7"/>'
    +'<path fill="#d2e7d5" d="M-260 -180H260V-75H-260ZM-260 75H260V180H-260ZM-260 -68H-120V68H-260ZM120 -68H260V68H120Z"/>'
    +'<rect x="-108" y="-67" width="216" height="134" rx="28" fill="#cee5d1"/>'
    +'<rect x="-100" y="-57" width="200" height="114" rx="25" fill="#e3ebdf"/>'
    +'<g fill="none" stroke="#ffffff" stroke-width="5"><path d="M-260 -71H260M-260 71H260M-114 -180V180M114 -180V180"/><rect x="-99" y="-57" width="198" height="114" rx="26" stroke-width="3"/>'
    +'<path stroke-width="2.6" d="M-160 0H-75M75 0H160M0 -90V90M-46 -91V-42M46 91V42M-116 -70L-78 -31M116 70L78 31M-116 70L-78 31M116 -70L78 -31"/></g>'
    +'<g stroke="#c9d1ca" stroke-width=".6" fill="#d9ded9"><rect x="-89" y="-112" width="62" height="27" rx="1"/><rect x="10" y="-108" width="47" height="22" rx="1"/><rect x="-98" y="83" width="26" height="20"/><rect x="-44" y="83" width="37" height="25"/><rect x="30" y="85" width="64" height="17"/><rect x="-162" y="-51" width="32" height="30"/><rect x="131" y="15" width="50" height="26"/></g>'
    +trees+'<rect x="-84" y="-42" height="84" width="168" rx="42" fill="#e8baa8"/>'
    +'<g stroke="#fff4eb" stroke-width=".25" fill="none">'+lanes+'</g>'
    +'<rect x="-77" y="-35" width="154" height="70" rx="35" fill="url(#grass)"/>'
    +'<g stroke="#f3fcf3" stroke-width=".42" fill="none"><rect x="-50" y="-30" width="100" height="60"/><path d="M0 -30V30M-50 -18H-34V18H-50M50 -18H34V18H50M-50 -8H-44V8H-50M50 -8H44V8H50 M-50 -4H-52V4H-50M50 -4H52V4H50"/><circle r="9"/><path d="M-34 -6A9 9 0 0 1 -34 6M34 -6A9 9 0 0 0 34 6"/></g>';
  const metres=111195.0802335329;
  const stadium=L.svgOverlay(scene,[[-180/metres,-260/metres],[180/metres,260/metres]],{
    pane:'tilePane',interactive:false
  });
  const base=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{
    attribution:'© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap contributors</a>',
    maxNativeZoom:19,maxZoom:22,noWrap:true,updateWhenIdle:true,keepBuffer:1
  });
  let isDemo, warned=false, lastRoads=null, lastShow=false, cursor=null, lastFit;
  let autoFit=false;
  base.on('tileerror',()=>{if(!warned&&!isDemo){warned=true;onTileError();}});
  function useBase(demo){
    if (isDemo===demo) return;
    isDemo=demo; warned=false;
    document.getElementById('map').classList.toggle('online',!demo);
    (demo?base:stadium).remove();
    if(!demo)map.setView([34,105],4,{animate:false});
    (demo?stadium:base).addTo(map);
    lastRoads=null;lastShow=false;network.clearLayers();
  }
  function fit(points){
    if(points)lastFit=points;
    if(lastFit?.length)map.fitBounds(L.latLngBounds(lastFit.map(ll)),{
      paddingTopLeft:[50,73],paddingBottomRight:[72,45],maxZoom:20,animate:false
    });
    else if(!isDemo)map.setView([34,105],4,{animate:false});
    autoFit=true;
  }
  function drawProject(p,check,show,plan,hideCaption=false){
    useBase(p.demo);
    decorations.clearLayers();lines.clearLayers();
    if(lastRoads!==p.roads||lastShow!==show){
      network.clearLayers();lastRoads=p.roads;lastShow=show;
      if(show&&p.roads?.ways?.length)
        L.polyline(p.roads.ways.map(w=>w.points.map(ll)),{
          color:'#485f7b',weight:3,opacity:.67,interactive:false,renderer:surface
        }).addTo(network);
    }
    if(p.area.length>=3)L.polygon(p.area.map(ll),{
      color:'#3964ae', fillColor:'#81adde',fillOpacity:.07,weight:2.2,
      dashArray:'7 6',interactive:false
    }).addTo(lines);
    p.extra.forEach(pts=>line(pts,{color:'#8851aa',dashArray:'4 4',weight:4}));
    if(!p.points.length)return;
    const pts=p.points;
    line(pts,{weight:8,color:'#fff',opacity:.96});
    line(pts,{});
    const outside=check?.outside||[];
    if(outside.length)L.polyline(outside.map(i=>[ll(pts[i]),ll(pts[i+1])]),{
      color:'#cd4325',weight:5.5,interactive:false
    }).addTo(lines);
    pin(pts[0],'起','map-pin',[25,25]);
    const end=plan?.end??pts.at(-1);
    if(pts.length>1&&map.distance(ll(pts[0]),ll(end))>(plan?.closed?2:.01))
      pin(end,'终',plan?.closed?'map-pin finish':'map-pin end',[25,25]);
    if(p.demo&&!hideCaption&&check?.valid&&check.closed&&check.length>360&&check.length<450&&map.getZoom()>=17.6){
      pin({lat:0,lon:0},'<span>一圈 '+Math.round(check.length)+' 米</span>','innerCaption',[122,40]);
    }
    if(pts.length>1&&check?.valid){
      const targets=[.19,.67];
      let at=0;
      for(let i=1;i<pts.length&&targets.length;i++){
        const a=ll(pts[i-1]), b=ll(pts[i]), step=map.distance(a,b);
        if (step<1e-5)continue;
        while(targets.length&&targets[0]*check.length<=at+step){
          const ratio=(targets.shift()*check.length-at)/step;
          const pa=map.project(a,19), pb=map.project(b,19);
          const angle=Math.atan2(pb.y-pa.y,pb.x-pa.x)*180/Math.PI;
          pin({lat:a[0]+(b[0]-a[0])*ratio,lon:a[1]+(b[1]-a[1])*ratio},
            '<span class="direction" style="transform:rotate('+angle+'deg)"></span>',
            'map-route-arrow',[17,17]);
        }
        at+=step;
      }
    }
  }
  function drawDraft(edit){
    handles.clearLayers();draft.clearLayers();
    document.getElementById('map').classList.toggle('drawing',!!edit&&edit.type!=='detour');
    if(!edit)return;
    const pts=edit.points;
    const coords=edit.closed&&pts.length>1?[...pts,pts[0]]:pts;
    const detour=edit.type==='detour';
    const color=detour?'#006450':edit.type==='area'?'#2862c5':'#773d9a';
    line(coords,{weight:8,color:'white',opacity:.83},draft);
    const movement=line(coords,{color,weight:4,dashArray:detour?null:'8 4',
      interactive:edit.nodes,bubblingMouseEvents:false},draft);
    if(detour)return;
    if(edit.nodes)movement.on('click',e=>onInsert(point(e.latlng)));
    const screen=map.getBounds().pad(.1);
    const visible=pts.reduce((n,p)=>n+Number(screen.contains(ll(p))),0);
    const step=Math.max(1,Math.ceil(visible/650));
    let seen=0;
    pts.forEach((p,i)=>{
      if(!screen.contains(ll(p)) || (seen++%step&&i!==pts.length-1&&i!==0))return;
      const m=pin(p,'',i===0?'map-pin first':'map-pin node',i===0?[15,15]:[12,12],handles,
        {interactive:true,draggable:true,bubblingMouseEvents:false,title:'拖动调整，右键删除'});
      m.on('drag',ev=>{
        const l=coords.map(ll);
        l[i]=ev.target.getLatLng();
        if(edit.closed&&i===0)l[l.length-1]=l[0];
        movement.setLatLngs(l);
      });
      m.on('dragend',()=>onNode(i,point(m.getLatLng())));
      m.on('contextmenu',()=>onRemove(i));
    });
  }
  function position(p){
    if(cursor&&!p){cursor.remove();cursor=null;}
    if(p){
      if(cursor)cursor.setLatLng(ll(p));
      else cursor=pin(p,'','map-pin moving',[17,17],map,{zIndexOffset:1500});
    }
  }
  map.on('click',e=>onPoint(point(e.latlng)));
  map.on('movestart',()=>{autoFit=false;});
  new ResizeObserver(()=>{
    const refit=autoFit;
    map.invalidateSize({pan:false});
    if(refit&&lastFit?.length)fit(lastFit);
  }).observe(map.getContainer());
  return {
    map,ll,fit,drawProject,drawDraft,position,
    bounds(points){
      const b=points.length?L.latLngBounds(points.map(ll)):map.getBounds();
      return {north:b.getNorth(),south:b.getSouth(),west:b.getWest(),east:b.getEast()};
    }
  };
}
