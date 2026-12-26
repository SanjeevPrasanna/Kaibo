import cytoscape, { Core,ElementDefinition } from 'cytoscape'
import {useEffect,useMemo,useRef,useState} from 'react'
import {Call,Edge,Trace,colors,num,short} from './model'

const line:Record<string,string>={direct:'#728098',rpc:'#68d9bb',async:'#9aaeff',ratis:'#eab566'}
const clip=(s:string)=>s.length<=24?s:s.slice(0,21)+'…'
type Props={
  trace:Trace; focus:string; selected:Call; edge?:Edge; matches:Set<string>
  choose:(call:Call,edge?:Edge)=>void; center:(call:Call)=>void
}

function neighborhood(t:Trace,focus:string,depth:number,match:Set<string>){
  const layers=new Map<number,string[]>([[0,[focus]]])
  const nodes=new Set([focus])
  let stage=[focus]
  for(let i=1;i<=depth;i++){
    const next:string[]=[]
    for(const id of stage){
      const links=[...(t.adjacent.get(id)??[])]
      const other=(e:Edge)=>e.from===id?e.to:e.from
      const weight=(e:Edge)=>(e.type!=='direct'?4:0)+(match.has(other(e))?2:0)+Number(e.from===id)
      links.sort((a,b)=>weight(b)-weight(a)||b.calls.length-a.calls.length)
      for(const e of links){
        const key=other(e)
        const level=e.from===id?i:-i
        const list=layers.get(level)??[]
        if(nodes.has(key)||list.length>=5) continue
        nodes.add(key); next.push(key); list.push(key); layers.set(level,list)
      }
    }
    stage=next
  }
  const items:ElementDefinition[]=[]
  const included=new Set<string>()
  for(const [level,group] of layers){
    group.forEach((id,i)=>{
      const m=t.methods.get(id)!.data
      const svc=t.service(id)
      items.push({data:{id,label:clip(short(m))+'\n'+clip(m.name)+'\n'+svc+'  ·  '+num(t.groups.get(id)!.length)+' calls',
        color:colors[svc],emphasis:match.has(id)?1:.42},position:{x:level*265,y:(i-(group.length-1)/2)*112}})
      for(const link of t.adjacent.get(id)??[]){
        if(!nodes.has(link.from)||!nodes.has(link.to)||included.has(link.id)) continue
        included.add(link.id)
        items.push({data:{id:link.id,source:link.from,target:link.to,
          label:(link.type==='direct'?'':link.type.toUpperCase()+' ')+num(link.calls.length),
          color:line[link.type],pattern:link.type==='direct'?'solid':'dashed'}})
      }
    })
  }
  return {items,count:nodes.size,edges:included.size}
}
export function Graph({trace,focus,selected,edge,matches,choose,center}:Props){
  const el=useRef<HTMLDivElement>(null),core=useRef<Core|null>(null)
  const [depth,setDepth]=useState(1)
  const model=useMemo(()=>neighborhood(trace,focus,depth,matches),[trace,focus,depth,matches])
  const actions=useRef({choose,center})
  actions.current={choose,center}
  useEffect(()=>{
    const cy=cytoscape({
      container:el.current!, elements:model.items,layout:{name:'preset',fit:false}, minZoom:0.12,maxZoom:2.4,
      boxSelectionEnabled:false, autounselectify:true,
      style:[
        {selector:'node',style:{
          shape:'round-rectangle',width:194,height:74,'background-color':'#1c232f',
          'border-color':'data(color)','border-width':1.5,opacity:(node:cytoscape.NodeSingular)=>node.data('emphasis'),
          label:'data(label)',color:'#e7edf8','text-wrap':'wrap','text-valign':'center',
          'font-size':12,'line-height':1.36,'font-family':'SFMono-Regular, Menlo, monospace'
        }},
        {selector:'edge',style:{
          'curve-style':'bezier','target-arrow-shape':'triangle','target-arrow-color':'data(color)',
          width:1.7,'line-color':'data(color)','line-style':edge=>edge.data('pattern'),'arrow-scale':1,
          color:'#eff3fb',label:'data(label)','text-background-color':'#151b24',
          'text-background-opacity':1,'text-background-padding':'4px','font-size':11,'font-weight':600
        }},
        {selector:'node.active',style:{'border-width':3,'background-color':'#2a3953',opacity:1}},
        {selector:'edge.active',style:{width:3.5,'line-color':'#e1eaff','target-arrow-color':'#e1eaff'}}
      ]
    })
    core.current=cy
    cy.on('tap','node',e=>actions.current.choose(trace.groups.get(e.target.id())![0]))
    cy.on('dbltap','node',e=>actions.current.center(trace.groups.get(e.target.id())![0]))
    cy.on('tap','edge',e=>{
      const link=trace.links.get(e.target.id())!
      actions.current.choose(link.calls[0],link)
    })
    cy.on('mouseover','node, edge',()=>{el.current!.style.cursor='pointer'})
    cy.on('mouseout','node, edge',()=>{el.current!.style.cursor='grab'})
    const fit=()=>{cy.resize();cy.fit(undefined,35); if(cy.zoom()>1.2) cy.zoom(1.2).center()}
    const obs=new ResizeObserver(fit)
    obs.observe(el.current!);fit()
    return ()=>{obs.disconnect();cy.destroy();core.current=null}
  },[trace,model])
  useEffect(()=>{
    const cy=core.current!
    cy.elements().removeClass('active')
    cy.getElementById(edge?.id??selected.method).addClass('active')
  },[selected,edge,model])
  function zoom(by:number){
    const cy=core.current!
    cy.zoom({level:cy.zoom()*by,renderedPosition:{x:cy.width()/2,y:cy.height()/2}})
  }
  return <div className="graph">
    <div className="canvas" ref={el} aria-label="Directed method graph"/>
    <div className="floating controls">
      <button onClick={()=>zoom(1.25)} title="Zoom in">＋</button>
      <button onClick={()=>zoom(.8)} title="Zoom out">−</button>
      <button onClick={()=>core.current?.fit(undefined,32)}>Fit</button>
      <button onClick={()=>setDepth(depth===2?1:2)}>{depth===2?'Collapse':'Expand'}</button>
    </div>
    <div className="floating legend">{Object.entries(line).map(([key,color])=><span key={key}>
      <i style={{borderColor:color,borderTopStyle:key==='direct'?'solid':'dashed'}}/>{key==='rpc'?'RPC':key}</span>)}</div>
    <div className="foot">{model.count} of {num(trace.groups.size)} methods · {num(trace.groups.size-model.count)} hidden · {model.edges} edges
      <span>Double-click to focus</span></div>
  </div>
}
