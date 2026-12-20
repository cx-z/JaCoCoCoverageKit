"""Observed Android host controls and read-only current-Cycle evidence for alignment tests."""
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile
import time
import xml.etree.ElementTree as ET
from host_coverage_console import upload_finished


class AlignmentDevice:
    """One authorized adb device; input helpers require fresh observed nodes."""
    def __init__(self, adb, pipeline, evidence, serial=None):
        self.command=[str(adb)]+(['-s',serial] if serial else [])
        self.pipeline=Path(pipeline);self.evidence=Path(evidence)
        self.metadata=json.loads((self.pipeline/'work/metadata.json').read_bytes())
        self.package=self.metadata['application_id'];self.build=self.metadata['build_id'];self.cycle=self.metadata['cycle_id']
        self.ui_path='/data/local/tmp/coverage-alignment-'+self.build+'.xml'
        self.observation=0
        self.session=str(time.time_ns())

    def call(self,*args,timeout=45):
        result=subprocess.run(self.command+list(args),capture_output=True,timeout=timeout)
        if result.returncode:raise RuntimeError('adb operation failed; device state retained')
        return result.stdout

    def ui(self):
        # UIAutomator can transiently fail to acquire an idle hierarchy; retry only
        # this read operation. Input/install/network mutations are never replayed.
        for attempt in range(3):
            result=subprocess.run(self.command+['shell','uiautomator','dump',self.ui_path],capture_output=True,timeout=45)
            if result.returncode==0:break
            with (self.evidence/'ui-dump-errors.log').open('ab') as stream:
                stream.write(result.stdout+result.stderr)
            if attempt==2:raise RuntimeError('UI hierarchy unavailable; device state retained')
            time.sleep(.5)
        raw=self.call('shell','cat',self.ui_path);self.observation+=1
        (self.evidence/('ui-'+self.session+'-'+str(self.observation)+'.xml')).write_bytes(raw)
        return ET.fromstring(raw)

    @staticmethod
    def bounds(node):
        values=tuple(map(int,re.findall(r'\d+',node.get('bounds',''))))
        if len(values)!=4 or values[2]<=values[0] or values[3]<=values[1]:raise AssertionError('invalid observed bounds')
        return values

    def tap_node(self,node,long=False):
        a,b,c,d=self.bounds(node);x,y=str((a+c)//2),str((b+d)//2)
        if long:self.call('shell','input','swipe',x,y,x,y,'900')
        else:self.call('shell','input','tap',x,y)

    def find(self,predicate,up=None,attempts=9):
        for attempt in range(attempts):
            tree=self.ui();nodes=[node for node in tree.iter('node') if node.get('package')==self.package]
            matches=[]
            for node in nodes:
                if not predicate(node):continue
                try:self.bounds(node)
                except AssertionError:continue
                matches.append(node)
            if len(matches)==1:return matches[0]
            if len(matches)>1:raise AssertionError('ambiguous observed control')
            if up is None or attempt+1==attempts:break
            if not nodes:raise AssertionError('target host is not foreground')
            left,top,right,bottom=self.bounds(nodes[0]);x=str((left+right)//2)
            high,low=top+(bottom-top)*3//10,top+(bottom-top)*8//10
            self.call('shell','input','swipe',x,str(high if up else low),x,str(low if up else high),'350')
        raise AssertionError('expected host control not visible')

    def tap_text(self,text,up=False):
        node=self.find(lambda node:node.get('text','').casefold()==text.casefold(),up=up)
        if node.get('enabled')!='true':raise AssertionError('observed control disabled')
        self.tap_node(node)

    def debug(self):
        def entry():
            tree=self.ui()
            if any(node.get('text')=='代码覆盖率' for node in tree.iter('node')):return (True,None)
            candidates=[node for node in tree.iter('node') if node.get('package')==self.package and node.get('resource-id','').endswith('/tab_home')]
            if len(candidates)!=1 and any(node.get('resource-id','').endswith('/login_brand') for node in tree.iter('node')):
                candidates=[node for node in tree.iter('node') if node.get('package')==self.package and node.get('resource-id','').endswith('/iv_back')]
            if len(candidates)==1:return (False,candidates[0])
            return None
        already,node=self.wait(entry,30)
        if already:return
        self.tap_node(node,long=True)
        self.wait(lambda:any(node.get('text')=='代码覆盖率' for node in self.ui().iter('node')),20)

    def console(self):
        self.tap_text('代码覆盖率',up=True)
        self.wait(lambda:any(node.get('text')=='覆盖率网络验证' for node in self.ui().iter('node')),20)

    def status(self):
        return self.find(lambda node:'运行状态：' in node.get('text',''),up=False).get('text','')

    def upload(self):self.tap_text('上传覆盖数据',up=True)
    def finished(self):return upload_finished(self.status())
    def stop(self):self.call('shell','am','force-stop',self.package)
    def start(self):
        component=self.call('shell','cmd','package','resolve-activity','--brief','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER',self.package).decode().strip().splitlines()[-1]
        self.call('shell','am','start','-W','-n',component)

    def snapshot(self,builds=None,label=None):
        """Read only selected Build directories; old-Cycle payloads are not repeatedly pulled."""
        files={}
        for build in builds or [self.build]:
            if not re.fullmatch(r'[0-9a-f-]{36}',build):raise ValueError('invalid Build identity')
            directory='no_backup/coverage-v1/'+build
            exists=subprocess.run(self.command+['shell','run-as',self.package,'test','-d',directory],capture_output=True,timeout=20)
            if exists.returncode:continue
            raw=self.call('exec-out','run-as',self.package,'tar','-cf','-',directory,timeout=60)
            if label:(self.evidence/(label+'-'+build+'.tar')).write_bytes(raw)
            with tarfile.open(fileobj=io.BytesIO(raw)) as archive:
                for member in archive:
                    if member.isfile():files[member.name]=archive.extractfile(member).read()
        objects={}
        for path,raw in files.items():
            if not path.endswith('/envelope.json'):continue
            envelope=json.loads(raw);metadata=envelope['metadata'];directory=path.rsplit('/',1)[0]
            if metadata['cycle_id']!=self.cycle:raise AssertionError('selected Build changed Cycle')
            payload=files.get(directory+'/payload.exec')
            if payload is not None and (len(payload)!=envelope['size'] or hashlib.sha256(payload).hexdigest()!=envelope['sha256']):raise AssertionError('immutable source changed')
            objects[metadata['run_id']]=dict(directory=directory,envelope=envelope,payload=payload,state=json.loads(files[directory+'/state.json']) if directory+'/state.json' in files else None)
        return objects

    @staticmethod
    def wait(check,seconds=30):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            result=check()
            if result:return result
            time.sleep(.5)
        raise AssertionError('observed device condition timed out')
