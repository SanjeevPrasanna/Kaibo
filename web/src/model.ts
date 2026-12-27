export type Method = {
  owner:string; name:string; descriptor:string; line:number; file?:string; loader:string; origin:string
}
export type Meta = {method:string; data:Method; location:{status:string;path?:string}}
export type Call = {
  id:string; method:string; parent?:string; edge?:string; thread:number; name:string; seq:number
  time:number; exitSeq?:number; end?:number; error?:string; evidence?:string; kind?:string
}
export type Summary = {
  id:string; start:number; argv?:string[]; duration:number; code:number; participants:string[]; calls:number
  complete:boolean; reasons:string[]; traceIds:string[]; unknown:Record<string,number>; repo?:string
  agents:{agent:{id:string; service:string; scope:string; pid:number; java:string; tracing:string; failures:string[]; wallMillis:number; nano:number}
    calls:number; drops:number; pending:number; gaps:number; flushed:boolean}[]
}
export const colors:Record<string,string>={CLIENT:'#81abff', OM:'#68d9bb', SCM:'#eab566', DN:'#bf9af6'}
export const num=(n:number)=>n.toLocaleString()
export const time=(c:Call)=> {
  if (c.end===undefined) return 'open'
  const n=c.end-c.time
  return n>=1e9?(n/1e9).toFixed(2)+' s':n>=1e6?(n/1e6).toFixed(2)+' ms':n>=1000?(n/1000).toFixed(1)+' µs':n+' ns'
}
export const short=(m:Method)=>m.owner.split('.').pop()!
export const agentId=(key:string)=>key.split('.')[0]
export const threadId=(c:Call)=>agentId(c.id)+'.'+c.thread
export const fileLine=(m:Meta)=>(m.data.file??'No source')+(m.data.line?':'+m.data.line:'')
export const append=<T,>(map:Map<string,T[]>, key:string, value:T)=>{
  let list=map.get(key)
  if(!list) map.set(key,list=[])
  list.push(value)
}
export type Edge={id:string; from:string; to:string; type:string; calls:Call[]}
export class Trace {
  calls=new Map<string,Call>()
  methods=new Map<string,Meta>()
  threads=new Map<string,string>()
  children=new Map<string,Call[]>()
  groups=new Map<string,Call[]>()
  links=new Map<string,Edge>()
  adjacent=new Map<string,Edge[]>()
  services=new Map<string,string>()
  handoffs:Call[]=[]
  keyCalls=new Set<string>()
  keyMethods=new Set<string>()
  constructor(public info:Summary){
    info.agents.forEach(a=>this.services.set(a.agent.id,a.agent.service))
  }
  service=(key:string)=>this.services.get(agentId(key))??'?'
  read(line:string){
    if(!line) return
    const row:Call|Meta=JSON.parse(line)
    if('data' in row){ this.methods.set(row.method,row); return }
    this.calls.set(row.id,row)
    append(this.groups,row.method,row)
    append(this.children,row.parent??'',row)
    this.threads.set(threadId(row),this.service(row.id)+' · '+row.name+' #'+row.thread)
    if(row.edge && row.edge!=='direct') this.handoffs.push(row)
  }
  finish(){
    if(this.calls.size!==this.info.calls) throw Error('Saved trace is truncated')
    for(const c of this.calls.values()){
      if(!c.parent) continue
      const parent=this.calls.get(c.parent)
      if(!parent) throw Error('Missing recorded parent')
      const from=parent.method,to=c.method,type=c.edge!
      const id=from+'>'+to+':'+type
      let link=this.links.get(id)
      if(!link){
        link={from,to,type,id,calls:[]}
        this.links.set(id,link)
        append(this.adjacent,from,link)
        if(to!==from) append(this.adjacent,to,link)
      }
      link.calls.push(c)
    }
    // Only direct siblings on the same thread have a total order.
    for(const siblings of this.children.values()){
      siblings.sort((a,b)=>Number(a.edge!=='direct')-Number(b.edge!=='direct') ||
        threadId(a).localeCompare(threadId(b)) || a.seq-b.seq)
    }
    const boundaryParents=new Set(this.handoffs.map(c=>c.parent).filter((id):id is string=>!!id))
    for(const c of this.calls.values()){
      if(c.edge && c.edge!=='direct' || c.error || boundaryParents.has(c.id) || this.isKeyMethod(c)){
        this.keyCalls.add(c.id)
        this.keyMethods.add(c.method)
      }
    }
    return this
  }
  isKeyMethod(c:Call){
    const m=this.methods.get(c.method)?.data
    if(!m) return false
    const name=m.name,owner=m.owner.split('.').pop()!
    if(name==='<init>' || name==='<clinit>' || /(?:Protos?\$|\$Builder|Configuration|ConfigKey|OzoneAcl|TraceAllMethod)/.test(owner)) return false
    if(/^(?:get|set|is|has|toString|hashCode|equals|parse|build|newBuilder|writeTo|readFrom|forNumber)/.test(name)
      && !/^(?:getVolumeInfo|getBucketInfo|getKeyInfo|getBlock|readChunk|getPipeline|getContainer)/.test(name)) return false
    if(/(?:Shell|Command|Handler|Transport|TranslatorPB|RequestHandler|XceiverClient|Dispatcher|StateMachine|KeyManager|VolumeManager|BucketManager|BlockManager|PipelineManager)/.test(owner)
      && /^(?:execute|run|call|process|handle|submit|send|receive|dispatch|apply|preExecute|validateAndUpdateCache|checkAndUpdateDB|allocate|commit|create|delete|put|read|write|open|close|info|list|getVolumeInfo|getBucketInfo|getKeyInfo|getBlock|readChunk|getPipeline|getContainer)/i.test(name)) return true
    return /^OM.*(?:Request|Response)$/.test(owner)
      && /^(?:preExecute|validateAndUpdateCache|checkAndUpdateDB|addToDBBatch)$/.test(name)
  }
  wallTime(c:Call){
    const agent=this.info.agents.find(a=>a.agent.id===agentId(c.id))?.agent
    return agent?agent.wallMillis+c.time/1e6:this.info.start
  }
}
export async function load(id:string, signal:AbortSignal, progress:(n:number)=>void){
  if(!/^[a-f0-9-]{36}$/.test(id)) throw Error('Invalid session')
  const summary=await fetch(id+'/session.json',{signal})
  if(!summary.ok) throw Error('Session unavailable')
  const trace=new Trace(await summary.json())
  const events=await fetch(id+'/events.ndjson',{signal})
  if(!events.ok || !events.body) throw Error('Cannot read saved events')
  const reader=events.body.pipeThrough(new TextDecoderStream()).getReader()
  let rest='',last=performance.now()
  for(;;){
    const {done,value}=await reader.read()
    if(done) break
    const lines=(rest+value).split('\n')
    rest=lines.pop()!
    for(const line of lines) trace.read(line)
    if(performance.now()-last>80){
      progress(trace.calls.size)
      await new Promise(r=>setTimeout(r,0))
      last=performance.now()
    }
  }
  trace.read(rest)
  return trace.finish()
}
