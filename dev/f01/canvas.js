// Shared W01/W03 free canvas. Each editor supplies its own topology and persistence.
export function canvas({model, viewport, narrow, width, height, ids, allowed, restorePositions,
                        remember, render, validate, setArmed, edited, inspect, notice}) {
  const $ = id => document.getElementById(id);
  let x = 0, y = 0, scale = 1, armed, drag;
  function transform() {
    $("world").style.transform = "translate("+x+"px,"+y+"px) scale("+scale+")";
    viewport.style.backgroundSize = 22*scale+"px "+22*scale+"px";
    viewport.style.backgroundPosition = x+"px "+y+"px";
    $("scale").textContent = Math.round(100*scale)+"%";
  }
  function fit(reset=false) {
    if (!viewport.clientWidth || !model.positions) return;
    const points = ids().map(id => model.positions[id]);
    const left = Math.min(...points.map(p=>p.x)), top = Math.min(...points.map(p=>p.y));
    const w = Math.max(...points.map(p=>p.x))+width-left, h = Math.max(...points.map(p=>p.y))+height-top;
    scale = reset ? 1 : Math.min(1.15,(viewport.clientWidth-60)/w,(viewport.clientHeight-126)/h);
    x = (viewport.clientWidth-w*scale)/2-left*scale;
    y = (viewport.clientHeight-h*scale)/2-top*scale;
    transform();
  }
  function zoom(factor,cx=viewport.clientWidth/2,cy=viewport.clientHeight/2) {
    const next = Math.min(2,Math.max(.2,scale*factor));
    x = cx-(cx-x)*next/scale;
    y = cy-(cy-y)*next/scale;
    scale = next;
    transform();
  }
  $("fit").onclick = () => fit();
  $("reset").onclick = () => fit(true);
  $("minus").onclick = () => zoom(1/1.2);
  $("plus").onclick = () => zoom(1.2);
  viewport.onwheel = e => {
    e.preventDefault();
    const box = viewport.getBoundingClientRect();
    zoom(e.deltaY>0 ? 1/1.12 : 1.12,e.clientX-box.left,e.clientY-box.top);
  };
  new ResizeObserver(() => fit()).observe(viewport);
  narrow.onchange = () => {
    if (!model.positions) return;
    restorePositions();
    render();
    fit();
  };
  function local(e) {
    const box = viewport.getBoundingClientRect();
    return {x:(e.clientX-box.left-x)/scale,y:(e.clientY-box.top-y)/scale};
  }
  function anchor(id,out) {
    const p = model.positions[id];
    return narrow.matches ? [p.x+width/2,p.y+(out ? height : 0)] : [p.x+(out ? width : 0),p.y+height/2];
  }
  function svg(tag,d,style) {
    const item = document.createElementNS("http://www.w3.org/2000/svg",tag);
    if (d) item.setAttribute("d",d);
    if (style) item.setAttribute("class",style);
    return item;
  }
  function draw(pointer) {
    $("edges").replaceChildren();
    function curve(id,[ex,ey],style) {
      const [sx,sy] = anchor(id,true);
      const dx = narrow.matches ? 0 : Math.max(36,Math.abs(ex-sx)*.55);
      const dy = narrow.matches ? Math.max(30,Math.abs(ey-sy)*.55) : 0;
      // Route returning wires outside the cards, including self-loops.
      let d = "M"+sx+" "+sy+" C"+[sx+dx,sy+dy,ex-dx,ey-dy,ex,ey].join(" ");
      if (narrow.matches && ey<sy) {
        const lane = Math.min(sx,ex)-width/2-28;
        d = "M"+sx+" "+sy+" c0 36 "+(lane-sx)+" 36 "+(lane-sx)+" 0 V"+ey+
          " C"+[lane,ey-36,ex,ey-36,ex,ey].join(" ");
      } else if (!narrow.matches && ex<sx) {
        const lane = Math.min(sy,ey)-height/2-30;
        d = "M"+sx+" "+sy+" c46 0 46 "+(lane-sy)+" 0 "+(lane-sy)+" H"+ex+
          " C"+[ex-46,lane,ex-46,ey,ex,ey].join(" ");
      }
      const hit = svg("path",d,"hit");
      if (!style.includes("preview")) $("edges").append(hit);
      $("edges").append(svg("path",d,"wire "+style));
      return hit;
    }
    model.edges.forEach(([a,b],i) => {
      const path = curve(a,anchor(b,false),allowed(a,b) ? "" : "invalid");
      path.id = "edge-"+a+"-"+b;
      path.onclick = () => removeEdge(i);
    });
    if (pointer) curve(armed,[pointer.x,pointer.y],"preview");
  }
  function removeEdge(i) {
    model.edges.splice(i,1);
    edited();
  }
  function connect(id) {
    if (!armed) return notice("请先点按上游节点的实心输出端口。",true);
    if (!model.edges.some(([a,b]) => a===armed && b===id)) {
      model.edges.push([armed,id]);
      edited();
    } else arm(null);
  }
  function arm(id) {
    armed = id;
    setArmed(id);
    viewport.classList.toggle("connecting",!!armed);
    for (const port of viewport.querySelectorAll(".out")) port.classList.toggle("armed",port.dataset.id===id);
    validate();
    draw();
  }
  function moveCard(id) {
    const p = model.positions[id];
    $("card-"+id).style.transform = "translate("+p.x+"px,"+p.y+"px)";
  }
  viewport.onpointerdown = e => {
    if (!e.isPrimary || e.button || e.target.closest(".hit,.in")) return;
    const port = e.target.closest(".out");
    const id = e.target.closest(".card")?.dataset.id;
    const start = id ? model.positions[id] : {x,y};
    drag = {pointer:e.pointerId,id,start,cx:e.clientX,cy:e.clientY,wire:!!port,previous:armed};
    if (port) arm(id);
    else if (id) $("card-"+id).classList.add("moving");
    viewport.setPointerCapture(e.pointerId);
  };
  viewport.onpointermove = e => {
    if (drag?.pointer!==e.pointerId) return;
    const {id,start} = drag;
    const dx = e.clientX-drag.cx, dy = e.clientY-drag.cy;
    if (!drag.moved && Math.hypot(dx,dy)<4) return;
    drag.moved = true;
    if (drag.wire) draw(local(e));
    else if (id) {
      model.positions[id] = {x:start.x+dx/scale,y:start.y+dy/scale};
      moveCard(id);
      draw();
    } else {
      x = start.x+dx;
      y = start.y+dy;
      transform();
    }
  };
  viewport.onpointerup = e => {
    if (drag?.pointer!==e.pointerId) return;
    const {id,moved,wire,previous} = drag;
    drag = null;
    if (id) $("card-"+id).classList.remove("moving");
    if (wire) {
      const target = document.elementFromPoint(e.clientX,e.clientY)?.closest(".in");
      if (target) connect(target.dataset.id);
      else arm(moved || previous===id ? null : id);
    } else if (!moved) {
      arm(null);
      inspect(id);
      if (id && narrow.matches) $("inspector").scrollIntoView({block:"nearest"});
    } else if (id) remember();
  };
  viewport.onlostpointercapture = e => {
    if (drag?.pointer===e.pointerId) cancelDrag();
  };
  function cancelDrag() {
    if (drag?.id) {
      model.positions[drag.id] = drag.start;
      moveCard(drag.id);
      $("card-"+drag.id).classList.remove("moving");
    }
    drag = null;
    arm(null);
  }
  document.addEventListener("keydown",e => {
    if (e.key==="Escape" && model.positions && !$("editor").hidden) {
      if (drag || armed) cancelDrag();
      else inspect(null);
    }
  });
  return {fit, local, removeEdge, arm, connect, moveCard, svg, draw, cancelDrag};
}
