import {useEffect,useMemo,useRef,useState} from 'react'
import {createRoot} from 'react-dom/client'
import {Call,Trace,Edge,load,num,colors,short,time,fileLine,threadId,agentId} from './model'
import {Graph} from './Graph'
import {Chronology} from './Chronology'
import './style.css'

type Choose=(c:Call,edge?:Edge)=>void
const service=(t:Trace,c:Call)=><span className="service" style={{color:colors[t.service(c.id)]}}>{t.service(c.id)}</span>
const method=(t:Trace,c:Call)=>t.methods.get(c.method)!
const label=(t:Trace,c:Call)=>short(method(t,c).data)+'.'+method(t,c).data.name
const outcome=(c:Call)=>c.error??(c.end===undefined?'Unfinished':'Returned')
function Tree({trace:t,selected,choose,matching}:{trace:Trace;selected:Call;choose:Choose;matching:Set<string>}){
  const [open,setOpen]=useState(new Set<string>()), [offset,setOffset]=useState(0)
  const [branch,setBranch]=useState('')
  const anchor=useRef<HTMLDivElement>(null)
  function reveal(c:Call){
    const expanded=new Set<string>([c.id])
    let ancestor=c
    let index=0
    while(ancestor.parent){
      index+=1+t.children.get(ancestor.parent)!.indexOf(ancestor)
      expanded.add(ancestor.parent)
      ancestor=t.calls.get(ancestor.parent)!
    }
    index+=t.children.get('')!.indexOf(ancestor)
    setOpen(expanded);setBranch('');setOffset(Math.max(0,index-40))
  }
  useEffect(()=>{reveal(selected)},[t])
  const rows=useMemo(()=>{
    const result:{call:Call;level:number}[]=[]
    const stack=(branch?[t.calls.get(branch)!]:t.children.get('')??[]).map(call=>({call,level:0})).reverse()
    let skipped=0
    while(stack.length && result.length<=180){
      const entry=stack.pop()!
      if(skipped++>=offset) result.push(entry)
      if(!open.has(entry.call.id)) continue
      const kids=t.children.get(entry.call.id)??[]
      for(let i=kids.length-1;i>=0;i--) stack.push({call:kids[i],level:entry.level+1})
    }
    return result
  },[t,open,offset,branch])
  useEffect(()=>{anchor.current?.scrollIntoView({block:'nearest'})},[selected,rows])
  return <div className="tree">
    <div className="rowTools">
      <button onClick={()=>{setBranch('');setOpen(new Set());setOffset(0)}}>All roots</button>
      <button onClick={()=>reveal(selected)}>Show ancestry</button>
      <button onClick={()=>{setBranch(selected.id);setOpen(new Set([selected.id]));setOffset(0)}}>Isolate branch</button>
      <small>{branch?'One branch':'Independent branches unordered'}</small>
    </div>
    <div className="treeScroll">
      {offset>0&&<button className="more" onClick={()=>setOffset(Math.max(0,offset-180))}>Earlier rows ↑</button>}
      {rows.slice(0,180).map(({call:c,level})=>{
        const kids=t.children.get(c.id)?.length??0
        const active=c===selected
        return <div ref={active?anchor:null} key={c.id} className={'treeRow '+(active?'selected ':matching.has(c.id)?'':'muted')}
             style={{paddingLeft:8+level*17}}>
          <button disabled={!kids} aria-label={open.has(c.id)?'Collapse':'Expand'} onClick={()=>{
            const after=new Set(open)
            if(after.has(c.id)) after.delete(c.id);else after.add(c.id)
            setOpen(after)
          }}>{kids?open.has(c.id)?'▾':'▸':'·'}</button>
          <button className="callRow" onClick={()=>choose(c)}>
            <span>{service(t,c)} {c.edge!=='direct'&&<b>{c.edge} </b>}{label(t,c)}
              {!!kids&&<small> {kids}</small>} {c.error&&<em>{c.error}</em>}
              <small className="sub">{c.name} #{c.thread} · {fileLine(method(t,c))}</small>
            </span><code>{time(c)}</code>
          </button>
        </div>
      })}
      {rows.length>180&&<button className="more" onClick={()=>setOffset(offset+180)}>Next rows ↓</button>}
    </div>
    <div className="foot">{Math.min(rows.length,180)} shown · {num(t.calls.size)} recorded · dimmed rows are outside filters</div>
  </div>
}

function Details({trace:t,selected:c,edge,choose,focus,showTrace}:{
  trace:Trace;selected:Call;edge?:Edge;choose:Choose;focus:()=>void;showTrace:()=>void
}){
  const meta=method(t,c),m=meta.data
  const path=meta.location.path
  const calls=edge?.calls??t.groups.get(c.method)!
  const index=calls.indexOf(c)
  const kids=t.children.get(c.id)??[]
  const parent=c.parent?t.calls.get(c.parent):undefined
  const [limit,setLimit]=useState(25)
  const [copied,setCopied]=useState('')
  useEffect(()=>{setCopied('');setLimit(25)},[c])
  function link(other:Call){
    return <button key={other.id} className="related" onClick={()=>choose(other)}>
      <span>{service(t,other)} {label(t,other)}</span><small>{time(other)}</small>
    </button>
  }
  return <aside className="details">
    <h3>{edge?'Edge invocations':'Invocation'} <span>{service(t,c)} #{c.id.split('.')[1]}</span></h3>
    <div className="pager">
      <button disabled={!index} onClick={()=>choose(calls[index-1],edge)}>‹</button>
      <span><input key={c.id} type="number" min={1} max={calls.length} aria-label="Go to invocation" defaultValue={index+1}
        onKeyDown={e=>{if(e.key==='Enter')e.currentTarget.blur()}}
        onBlur={e=>{const n=e.currentTarget.valueAsNumber
          if(calls[n-1]) choose(calls[n-1],edge);else e.currentTarget.value=String(index+1)}}/> of {num(calls.length)} {edge?edge.type:'method'} calls</span>
      <button disabled={index===calls.length-1} onClick={()=>choose(calls[index+1],edge)}>›</button>
    </div>
    <div className="signature"><small>{m.owner}</small><h2>{m.name}</h2><code>{m.descriptor}</code></div>
    <div className="actions"><button onClick={focus}>Focus graph</button><button onClick={showTrace}>Show in trace</button></div>
    <dl>
      <dt>Duration</dt><dd>{time(c)}</dd>
      <dt>Outcome</dt><dd className={c.error||c.end===undefined?'warn':''}>{outcome(c)}</dd>
      <dt>Thread</dt><dd>{c.name} #{c.thread}</dd>
      <dt>Sequence</dt><dd>{c.seq} → {c.exitSeq??'open'}</dd>
      <dt>JVM offset</dt><dd>+{(c.time/1e6).toFixed(3)} ms</dd>
      <dt>Agent</dt><dd title={agentId(c.id)}>{agentId(c.id).slice(0,8)}</dd>
    </dl>
    <h3>Source <span>{meta.location.status}</span></h3>
    <code className="path">{path??m.file??'Unavailable'}{m.line?':'+m.line:' · line unavailable'}</code>
    {path&&<button className="copy" onClick={async()=>{
      try{await navigator.clipboard.writeText(path+(m.line?':'+m.line:''));setCopied('Copied')}
      catch{setCopied('Select path above')}
    }}>{copied||'Copy source path'}</button>}
    {c.kind&&<><h3>Boundary</h3><p>{c.kind}</p><code className="path">{c.evidence??(c.edge==='async'?'Observed callback':'Identity unavailable')}</code></>}
    <h3>Caller <span>{c.edge}</span></h3>
    {parent?link(parent):<small>{t.service(c.id)==='CLIENT'?'Client root':'Unresolved parent'}</small>}
    <h3>Children <span>{num(kids.length)}</span></h3>
    {kids.slice(0,limit).map(link)}
    {kids.length>limit&&<button className="more" onClick={()=>setLimit(limit+25)}>More children</button>}
  </aside>
}

function Health({t}:{t:Trace}){
  const s=t.info
  return <details className="health">
    <summary>Capture details · {num(Object.values(s.unknown).reduce((a,b)=>a+b,0))} unmapped methods</summary>
    <div><p>{s.repo??'No repository configured'}</p>
      {s.agents.map(h=><p key={h.agent.id}><strong>{h.agent.service} · PID {h.agent.pid} · Java {h.agent.java}</strong> · {num(h.calls)} calls · {h.drops} dropped · {h.gaps} gaps · {h.pending} pending · {h.flushed?'flushed':'no flush'} · {h.agent.tracing}<br/>
        <code>{h.agent.scope}</code></p>)}
      <p>{Object.entries(s.unknown).map(([status,n])=>num(n)+' '+status).join(' · ')}</p>
      {s.traceIds.map(id=><code key={id}>Trace {id} </code>)}
      <p><a href={s.id+'/session.json'} download>Session JSON</a>　<a href={s.id+'/events.ndjson'} download>Full event data ↓</a></p>
    </div>
  </details>
}

function Explorer({t}:{t:Trace}){
  const s=t.info
  const initial=t.handoffs.find(c=>c.edge==='rpc')
  const start=initial?.parent?t.calls.get(initial.parent)!:t.children.get('')?.[0]
  const [selection,setSelection]=useState<{call:Call;edge?:Edge}>({call:start!})
  const [focus,setFocus]=useState(start?.method)
  const [view,setView]=useState('Call graph')
  const [revision,setRevision]=useState(0)
  const [query,setQuery]=useState(''),[role,setRole]=useState(''),[thread,setThread]=useState('')
  const [limit,setLimit]=useState(70)
  const [onlyLinks,setOnlyLinks]=useState(false)
  const [keyOnly,setKeyOnly]=useState(false)
  const selected=selection.call
  const choose:Choose=(call,edge)=>setSelection({call,edge})
  const center=(c:Call)=>{choose(c);setFocus(c.method);setView('Call graph')}
  const filtered=useMemo(()=>{
    const matching=new Set<string>(), groups=new Map<string,Call[]>()
    const q=query.toLowerCase()
    for(const [key,meta] of t.methods){
      const m=meta.data
      if(role && role!==t.service(key) || ![m.owner+'.'+m.name,m.descriptor,meta.location.path,m.file].join(' ').toLowerCase().includes(q)) continue
      const subset=t.groups.get(key)!.filter(c=>(!thread || thread===threadId(c))
        &&(!onlyLinks||c.edge&&c.edge!=='direct')&&(!keyOnly||t.keyCalls.has(c.id)))
      if(subset.length){ groups.set(key,subset);subset.forEach(c=>matching.add(c.id)) }
    }
    return {matching,groups,keys:new Set(groups.keys()),entries:Array.from(groups).sort((a,b)=>b[1].length-a[1].length)}
  },[t,role,thread,query,onlyLinks,keyOnly])
  useEffect(()=>setLimit(70),[query,role,thread,onlyLinks,keyOnly])
  const filteredOn=Boolean(query||role||thread||onlyLinks||keyOnly)
  return <>
    <section className="summary">
      <div className="cmd"><span>›</span><code>{s.argv?.map(a=>/\s/.test(a)?JSON.stringify(a):a).join(' ')??'Command withheld'}</code></div>
      <div className="stats"><strong className={s.complete?'good':'warn'}>{s.complete?'Complete within scope':'Incomplete'}</strong>
        <span className={s.code?'warn':''}>Exit {s.code}</span><span>{num(s.duration)} ms</span>
        <span>{num(s.calls)} calls</span>{s.participants.map(p=><b key={p} style={{color:colors[p]}}>● {p}</b>)}
        <Health t={t}/>
      </div>
      {!!s.reasons.length&&<div className="issues">{s.reasons.join(' · ')}</div>}
    </section>
    {!selected?<div className="empty">No recorded calls. Check the capture details above.</div>:<main>
      <aside className="search">
        <div className="filters">
          <h3>Methods <span>{num(filtered.groups.size)} / {num(t.groups.size)}</span></h3>
          <input type="search" aria-label="Search methods" placeholder="Search method, class, file…" value={query} onChange={e=>setQuery(e.target.value)}/>
          <select aria-label="Filter service" value={role} onChange={e=>{setRole(e.target.value);setThread('')}}>
            <option value="">All services</option>{s.participants.map(p=><option key={p}>{p}</option>)}
          </select>
          <select aria-label="Filter thread" value={thread} onChange={e=>setThread(e.target.value)}>
            <option value="">All threads</option>{Array.from(t.threads).filter(([id])=>!role||role===t.service(id)).map(([id,n])=><option key={id} value={id}>{n}</option>)}
          </select>
          <label><input type="checkbox" checked={onlyLinks} onChange={e=>setOnlyLinks(e.target.checked)}/> Handoffs only</label>
          <label><input type="checkbox" checked={keyOnly} onChange={e=>setKeyOnly(e.target.checked)}/> Key methods</label>
          {keyOnly&&<small>Heuristic: command, request handler, transport, storage and handoff methods. Full trace retained.</small>}
          {filteredOn&&<small>{num(filtered.matching.size)} matching calls · full context retained</small>}
        </div>
        <div className="list">{filtered.entries.slice(0,limit).map(([key,list])=>{
          const c=list[0],m=method(t,c).data
          return <button key={key} title={m.owner+'.'+m.name+m.descriptor} className={'item '+(selected.method===key?'selected':'')}
            onClick={()=>{if(view==='Call graph')center(c);else{choose(c);setRevision(v=>v+1)}}}>
            <span>{m.name}<small className="sub">{service(t,c)} {short(m)}</small></span><small>{num(list.length)}</small>
          </button>
        })}
        {limit<filtered.groups.size&&<button className="more" onClick={()=>setLimit(limit+70)}>More methods</button>}
        {!filtered.entries.length&&<p>No matches</p>}</div>
      </aside>
      <section className="center">
        <nav>{['Call graph','Call trace','Service chronology'].map(v=><button key={v} className={view===v?'current':''} onClick={()=>setView(v)}>{v}</button>)}
          <button className="root" onClick={()=>{const c=t.children.get('')![0];choose(c);setFocus(c.method);setRevision(v=>v+1)}}>First root ↗</button>
        </nav>
        {view==='Call graph'?<Graph trace={t} focus={focus!} selected={selected} edge={selection.edge} matches={filtered.keys} choose={choose} center={center}/>:
          view==='Call trace'?<Tree key={revision} trace={t} selected={selected} choose={choose} matching={filtered.matching}/>:
          <Chronology trace={t} selected={selected} matching={filtered.matching} choose={choose}/>}
      </section>
      <Details trace={t} selected={selected} edge={selection.edge} choose={(c,e)=>{choose(c,e);if(view==='Call trace')setRevision(v=>v+1)}}
        focus={()=>center(selected)} showTrace={()=>{setView('Call trace');setRevision(v=>v+1)}}/>
    </main>}
  </>
}

function App(){
  const [ids,setIds]=useState<string[]>([])
  const [id,setId]=useState(location.hash.slice(1))
  const [trace,setTrace]=useState<Trace>()
  const [message,setMessage]=useState('Reading session…')
  useEffect(()=>{
    const update=()=>setId(location.hash.slice(1))
    window.addEventListener('hashchange',update)
    fetch('sessions').then(r=>r.json()).then((data:string[])=>{setIds(data);if(!location.hash && data.length) location.hash=data[0]})
      .catch(()=>setMessage('Collector unavailable. Reopen with kaibo view.'))
    return ()=>window.removeEventListener('hashchange',update)
  },[])
  useEffect(()=>{
    if(!id) return
    const abort=new AbortController()
    setTrace(undefined);setMessage('Reading session…')
    load(id,abort.signal,n=>setMessage('Reading '+num(n)+' calls…')).then(t=>{if(!abort.signal.aborted)setTrace(t)})
      .catch(e=>{if(!abort.signal.aborted)setMessage(e.message)})
    return ()=>abort.abort()
  },[id])
  return <>
    <header><svg width="23" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5">
      <path d="M5 3v18m0-9h5l8-8M10 12l8 8"/><circle cx="19" cy="4" r="2"/><circle cx="19" cy="20" r="2"/>
    </svg><strong>Kaibo</strong><span>Execution explorer</span>
      <small>{trace&&new Date(trace.info.start).toLocaleString()}</small>
      <select aria-label="Session" value={id} onChange={e=>location.hash=e.target.value}>
        {ids.map(i=><option key={i} value={i}>Session {i.slice(0,8)}</option>)}
      </select>
    </header>
    {trace?<Explorer key={id} t={trace}/>:<div className="empty">{message}</div>}
  </>
}
createRoot(document.getElementById('root')!).render(<App/>)
