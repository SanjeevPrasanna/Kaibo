import {useMemo,useState} from 'react'
import {Call,Trace,colors,num,short,time} from './model'

const pageSize=80, laneWidth=260, rowHeight=64, top=60
const wire:Record<string,string>={rpc:'#68d9bb',ratis:'#eab566',async:'#9aaeff'}

export function Chronology({trace,selected,matching,choose}:{
  trace:Trace;selected:Call;matching:Set<string>;choose:(c:Call)=>void
}){
  const [page,setPage]=useState(0)
  const calls=useMemo(()=>{
    const ids=new Set(Array.from(trace.keyCalls).filter(id=>matching.has(id)))
    for(const id of ids){
      const c=trace.calls.get(id)!
      if(c.edge&&c.edge!=='direct'&&c.parent&&trace.keyCalls.has(c.parent)) ids.add(c.parent)
    }
    return Array.from(ids).map(id=>trace.calls.get(id)!).sort((a,b)=>trace.wallTime(a)-trace.wallTime(b)
      || a.id.localeCompare(b.id))
  },[trace,matching])
  const count=Math.ceil(calls.length/pageSize)
  const current=Math.min(page,Math.max(0,count-1))
  const shown=calls.slice(current*pageSize,(current+1)*pageSize)
  const services=trace.info.participants.filter(s=>shown.some(c=>trace.service(c.id)===s))
  const lanes=new Map(services.map((s,i)=>[s,i]))
  const positions=new Map(shown.map((c,i)=>[c.id,{x:(lanes.get(trace.service(c.id))??0)*laneWidth+16,y:top+i*rowHeight}]))
  const height=top+shown.length*rowHeight+25,width=Math.max(1,services.length)*laneWidth
  const selectedIndex=calls.findIndex(c=>c.id===selected.id)
  return <div className="flow">
    <div className="rowTools">
      <strong>Service chronology</strong>
      <small>Approximate local clock · exact recorded handoffs</small>
      <button disabled={current===0} onClick={()=>setPage(current-1)}>Earlier</button>
      <span>{count?current+1:0} / {count}</span>
      <button disabled={current>=count-1} onClick={()=>setPage(current+1)}>Later</button>
      <button disabled={selectedIndex<0} onClick={()=>setPage(Math.floor(selectedIndex/pageSize))}>Selected</button>
    </div>
    <div className="flowScroll">
      {!shown.length?<p className="empty">No key methods match these filters.</p>:<div className="flowBoard" style={{width,height}}>
        {services.map((s,i)=><div key={s} className="flowLane" style={{left:i*laneWidth,width:laneWidth}}>
          <strong style={{color:colors[s]}}>{s}</strong>
        </div>)}
        <svg className="flowWires" width={width} height={height} aria-hidden="true">
          {shown.map(c=>{
            if(!c.parent || !c.edge || c.edge==='direct') return null
            const from=positions.get(c.parent),to=positions.get(c.id)
            if(!from||!to) return null
            const x1=from.x+112,y1=from.y+46,x2=to.x+112,y2=to.y
            return <path key={c.id} d={`M${x1} ${y1} C${x1} ${(y1+y2)/2},${x2} ${(y1+y2)/2},${x2} ${y2}`}
              fill="none" stroke={wire[c.edge]??'#8795a9'} strokeWidth="1.5" strokeDasharray="5 4"/>
          })}
        </svg>
        {shown.map(c=>{
          const pos=positions.get(c.id)!,m=trace.methods.get(c.method)!.data
          return <button key={c.id} className={'flowNode '+(selected.id===c.id?'selected':'')}
            style={{left:pos.x,top:pos.y,borderColor:colors[trace.service(c.id)]}} onClick={()=>choose(c)}
            title={m.owner+'.'+m.name+m.descriptor}>
            <span>{short(m)}.{m.name}</span>
            <small>{(trace.wallTime(c)-trace.info.start>=0?'+':'')+(trace.wallTime(c)-trace.info.start).toFixed(1)} ms
              {' · '}{c.edge&&c.edge!=='direct'?c.edge.toUpperCase():c.name+' #'+c.thread}{' · '}{time(c)}</small>
          </button>
        })}
      </div>}
    </div>
    <div className="foot">{num(shown.length)} of {num(calls.length)} key invocations and handoff parents shown · {num(trace.calls.size)} captured calls retained
      <span>Lines connect observed handoffs when both endpoints appear on this page</span></div>
  </div>
}
