"""BPI 2019 OCEL 압축본에서 원장 변환에 필요한 이벤트만 CSV로 추출한다.

사용법: python3 -I extract_bpi2019.py <BPIC19_ocel2.zip> <출력 폴더>
"""
import sys,zipfile,json,csv,io,time
from collections import Counter
from multiprocessing import Pool
KEEP={"Create Purchase Order Item","Record Goods Receipt","Cancel Goods Receipt","Record Invoice Receipt","Cancel Invoice Receipt",
"Record Subsequent Invoice","Cancel Subsequent Invoice","Record Service Entry Sheet","Clear Invoice","Vendor creates invoice","Vendor creates debit memo",
"Change Price","Change Quantity","Delete Purchase Order Item"}
SEP=b"\n    },\n    {\n"; START=b'"events": [\n    {\n'
def work(block):
    types=Counter(); miss=Counter(); bad=0; cases={}; o=io.StringIO(); w=csv.writer(o)
    for r in block.split(SEP):
        try: e=json.loads(b"{"+r+b"}")
        except ValueError: bad+=1; continue
        a={x["name"]:x["value"] for x in e["attributes"]}; t=e["type"]; types[t]+=1; c=a.get("cID")
        for k in ("cID","eCumNetWorth","cItemCat","cVendor"):
            if a.get(k) in (None,""): miss[k]+=1
        cases.setdefault(c,[a.get(k) for k in("cItemCat","cDocType","cItemType","cVendor","cCompany","cGR","cGRbasedInvVerif")])
        if t in KEEP: w.writerow([c,t,e["time"],a.get("eCumNetWorth"),a.get("idx"),a.get("ID")])
    return types,miss,bad,cases,o.getvalue()
def blocks(src):
    z=zipfile.ZipFile(src); f=z.open(z.namelist()[0]); b=b""
    rd=lambda: f.read(8<<20).replace(b"\r",b"")
    while START not in b:
        c=rd()
        if not c: sys.exit("events 시작 위치를 찾지 못함")
        b=b[-40:]+c
    b=b.split(START,1)[1]
    while c:=rd():
        b+=c; i=b.rfind(SEP)
        if i>=0: yield b[:i]; b=b[i+len(SEP):]
    yield b[:b.rindex(b"\n    }\n  ]")]
if __name__=="__main__":
    t0=time.time(); src,out=sys.argv[1:]; types=Counter(); miss=Counter(); bad=0; cases={}
    with Pool(4) as p, open(out+"/events.csv","w",newline="") as ev:
        ev.write("case,type,time,amount,idx,ID\r\n")
        for t,m,bd,cs,s in p.imap(work,blocks(src)):
            types+=t; miss+=m; bad+=bd; ev.write(s)
            for k,v in cs.items(): cases.setdefault(k,v)
    with open(out+"/cases.csv","w",newline="") as g:
        w=csv.writer(g); w.writerow(["case","cat","doctype","itemtype","vendor","company","gr","grbased"])
        for k,v in cases.items(): w.writerow([k]+v)
    print("events",sum(types.values()),"cases",len(cases),"parse_fail",bad,"missing",dict(miss),"sec",round(time.time()-t0))
    for k,v in types.most_common(): print(v,k)
