from infra import *
import requests,re,hashlib
from concurrent.futures import ThreadPoolExecutor
P=root/'build/samples'
sys.path[:0]=[str(P),str(P/'scripts')]
from curated_snapshot import select,insert,project,pymysql
def host(s):return run('docker','inspect','-f','{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}','roamly-cloud-'+s+'-1')
db=pymysql.connect(host=host('mysql'),user='root',password=values('core/.env')['MYSQL_ROOT_PASSWORD'],charset='utf8mb4',init_command="SET time_zone='+08:00'")
c=db.cursor()
if len(sys.argv)<2 or not re.fullmatch(r'roamly_seed_[0-9a-f]{24}',sys.argv[1]):
 raise SystemExit("Expected the installer's isolated seed database")
db.select_db(sys.argv[1])
data={}
for s in domains:
 t=(P/('roamly-'+s)/'src/main/resources/db/migration/V1__owned_business_baseline.sql').read_text()
 for name in re.findall(r'CREATE TABLE [`]?(\w+)',t):
  data[name]=select(c,name)
assert [len(data[n]) for n in ['shop','voucher_product','post','shop_review','voucher_order']]==[57,126,60,240,52]
import bcrypt
for admin in data['admin_user']:
 name=admin['username']
 assert re.fullmatch(r'[a-zA-Z0-9_.@-]+',name)
 admin['password_hash']=bcrypt.hashpw(secret('admin-'+name).encode(),bcrypt.gensalt()).decode()
 admin['force_password_change']=1
prods={r['id']:r for r in data['voucher_product']}
orders={r['id']:r for r in data['voucher_order']}
assert all(x['idempotency_key'].startswith('seed-order-') for x in orders.values())
for v in data['user_voucher']:
 for k in ['refund_anytime','refund_expired']:v[k]=prods[v['product_id']][k]
for v in data['voucher_refund']:v['product_title']=orders[v['order_id']]['product_title']
urls={};files={}
for m in data['media_asset']:
 path=m['storage_path']
 new=path.replace('/curated-', '/2026/12/curated-')
 assert new!=path
 urls.setdefault(path[-20:],new)
 m['storage_path']=new
 files[new[7:]]=P/'uploads'/path[7:]
for m in data['business_media_asset']:
 m['bucket_name']='roamly-business'
 key=m['object_key']
 files[key]=P/'uploads/merchant'/key
for row in data['shop']:
 row['discovery_version']=row['version']
 row['images']=urls[row['images'][-20:]]
assert len(files)==236 and all(x.is_file() for x in files.values())
receipt=P/'refund-demo.png'
assert hashlib.sha256(receipt.read_bytes()).hexdigest()=='97a62fdce1179f49f3e73695b3aed47a7de816c78586845bcdbbb461bfc6308f'
assert len(data['customer_service_attachment'])==1
item=data['customer_service_attachment'][0]
assert (item['id'],item['ticket_id'],item['message_id'],item['uploader_id'],item['status'])==(152001,150001,151001,3,'BOUND')
item.update(object_key='customer-service/150001/152001.png',bucket_name='roamly-business',byte_size=receipt.stat().st_size)
files[item['object_key']]=receipt
endpoint='http://'+host('seaweedfs')+':8333/roamly-business/'
def upload(k):
 path=files[k]
 assert re.fullmatch('[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)+',k)
 cfg='user = "roamly-storage:'+secret('s3-secret')+'"\n'
 args=['curl','--silent','--fail','--max-time','15','--config','-','--aws-sigv4','aws:amz:us-east-1:s3',endpoint+k]
 def fetch(*more):return sp.run(args+list(more),input=cfg.encode(),capture_output=True)
 result=fetch('-w','%{http_code}')
 if result.returncode and result.stdout[-3:]!=b'404':raise ValueError('storage read failed')
 if result.returncode:
  typ='image/jpeg' if k.endswith('.jpg') else 'image/png'
  x=fetch('-H','If-None-Match: *','--upload-file',str(path),'-H','Content-Type: '+typ)
  if x.returncode:raise ValueError('object upload '+k)
 result=fetch()
 if result.returncode or result.stdout!=path.read_bytes():raise ValueError('media '+k)
if '--upload' in sys.argv:
 upload(next(iter(files)))
 assert requests.get(endpoint+next(iter(files)),timeout=4).status_code in [401,403]
 with ThreadPoolExecutor(4) as pool:list(pool.map(upload,files))
 print('private storage verified',len(files),flush=True)
refs={'city','district','shop_type','content_section'}
for domain in domains:
 c.execute('USE roamly_'+domain)
 c.execute("SELECT count(*) FROM flyway_schema_history WHERE success=1")
 assert c.fetchone()[0]>0
 c.execute('SHOW TABLES')
 tables={t[0] for t in c.fetchall()}
 for name in sorted(tables & data.keys()):
  c.execute('SELECT COUNT(*) FROM '+name)
  count=c.fetchone()[0]
  if name in refs and count:assert count==len(data[name]),name
  elif '--verify' not in sys.argv:
   if count:raise ValueError('nonempty '+name)
   insert(c,name,data[name])
  c.execute('SELECT COUNT(*) FROM '+name)
  assert c.fetchone()[0]==len(data[name]),name
 if domain=='discovery':
  if '--verify' not in sys.argv:project(c,data['shop'],data['shop_type'],data['voucher_product'])
  for table,key,expected in [('shop_discovery_projection','shop_id',data['shop']),('product_discovery_projection','product_id',data['voucher_product'])]:
   assert {r[key] for r in select(c,table)}=={r['id'] for r in expected}
 print(domain,'OK')
if '--commit' in sys.argv:db.commit();print('inserted')
else:db.rollback()
db.close()
