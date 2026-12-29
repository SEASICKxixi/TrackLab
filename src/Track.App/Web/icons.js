'use strict';
// Shared line icons use the text colour of their control.
const trackIcons = (() => {
  const paths = {
    area:'M3 3h5v5H3zM16 3h5v5h-5zM3 16h5v5H3zM16 16h5v5h-5zM8 5.5h8M5.5 8v8M18.5 8v8M8 18.5h8',
    nodes:'M3 15h6v6H3zM15 3h6v6h-6zM9 15l6-6M8 6H3v5m13 7h5v-5',
    pencil:'M14 5l5 5M4 15l12-12q1-1 2 0l3 3q1 1 0 2L9 20l-6 1z',
    folder:'M3 17V5a1 1 0 0 1 1-1h5l3 3h8v3M4 20 2 10h20l-2 10z',
    save:'M4 3h12l5 5v13H3V3zM8 3v6h8V3M8 21v-7h8v7',
    report:'M12 3H5v18h14V10l-7-7v7h7M9 16v-1m3 1v-3m3 3v-2',
    down:'m6 9 6 6 6-6',
    loop:'M20 10a8 8 0 0 0-14-4L3 9m0-6v6h6m-5 5a8 8 0 0 0 14 4l3-3m0 6v-6h-6',
    reset:'M3 10a9 9 0 1 1 1.8 8M3 4v6h6',
    import:'M12 3v12m-5-5 5 5 5-5M3 15v5h18v-5',
    network:'M2 3h5v5H2zM17 3h5v5h-5zM9.5 16h5v5h-5zM7 5.5h10M5 8l5 8m9-8-5 8',
    undo:'m9 5-6 6 6 6m-6-6h11q7 0 7 8',
    redo:'m15 5 6 6-6 6m6-6H10q-7 0-7 8',
    stadium:'M9 5h6a7 7 0 0 1 0 14H9A7 7 0 0 1 9 5zM9 9h6a3 3 0 0 1 0 6H9a3 3 0 0 1 0-6z',
    map:'m2 6 7-3 6 3 7-3v15l-7 3-6-3-7 3zM9 3v15m6-12v15',
    pin:'M12 22s8-9 8-13a8 8 0 0 0-16 0c0 4 8 13 8 13M9.25 9a2.75 2.75 0 1 1 5.5 0 2.75 2.75 0 1 1-5.5 0',
    layers:'m2 8 10-5 10 5-10 5zM2 12l10 5 10-5M2 16l10 5 10-5',
    fit:'M8 3H3v5m13-5h5v5M3 16v5h5m8 0h5v-5M9 12h6m-3-3v6',
    plus:'M5 12h14M12 5v14', minus:'M5 12h14', x:'M6 6l12 12M18 6 6 18',
    distance:'M6 15a3 3 0 1 0 0 6 3 3 0 1 0 0-6M18 3a3 3 0 1 0 0 6 3 3 0 1 0 0-6M9 18h8a3 3 0 0 0 0-6H7a3 3 0 0 1 0-6h8',
    pace:'M4 18a10 10 0 1 1 16 0H4zM12 4v3m-6 1 2 2m9-1-5 6',
    clock:'M12 6a8 8 0 1 0 0 16 8 8 0 1 0 0-16M10 2h4m-2 4V2m6 6 2-2m-8 4v4l3 1',
    info:'M12 2a10 10 0 1 0 0 20 10 10 0 1 0 0-20m0 6v.25m0 3V16',
    check:'M12 2a10 10 0 1 0 0 20 10 10 0 1 0 0-20M7.5 12l3 3 6-6',
    warn:'M10.5 4Q12 1 13.5 4l8 14Q23 21 20 21H4q-3 0-1.5-3zM12 10v4m0 3v.1',
    play:'M6 4v16l14-8z', stop:'M5 5h14v14H5z',pause:'M6 5h4v14H6zM14 5h4v14h-4z',
    display:'M3 4h18v13H3zM12 17v4m-4 0h8',phone:'M6 3h12v18H6zM11 18h2',
    checkmark:'M4 12l5 5L20 6'
  };
  function icon(name){
    const s=document.createElementNS('http://www.w3.org/2000/svg','svg');
    const line=document.createElementNS(s.namespaceURI,'path');
    s.setAttribute('viewBox','0 0 24 24');
    s.setAttribute('class','icon');
    s.setAttribute('aria-hidden','true');
    line.setAttribute('d',paths[name]);
    if(['play','stop','pause'].includes(name))line.setAttribute('fill','currentColor');
    s.append(line);
    return s;
  }
  document.querySelectorAll('i[data-i]').forEach(i=>i.replaceWith(icon(i.dataset.i)));
  return icon;
})();
