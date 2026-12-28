from infra import *
for purpose,typ,total in [('review',2,54),('post',1,60)]:
 table='media_'+purpose+'_binding_state'
 checks=sql(f"""USE roamly_platform;
 SELECT count(*),count(distinct bound_id) FROM media_asset WHERE bound_type={typ} AND status=1 AND storage_path LIKE '/media/user/{purpose}/%/2026/12/curated-%';""")
 assert checks==f'{total}\t{total}'
 result=sql(f"""USE roamly_platform;
 START TRANSACTION;
 INSERT INTO {table}({purpose}_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
 SELECT a.bound_id,concat('{purpose}:',a.bound_id,':',left(sha2(cast(a.id as char),256),32)),a.owner_user_id,json_array(),json_array(a.id),'COMMITTED'
 FROM media_asset a LEFT JOIN {table} b ON a.bound_id=b.{purpose}_id
 WHERE a.bound_type={typ} AND a.status=1 AND a.storage_path LIKE '/media/user/{purpose}/%/2026/12/curated-%' AND b.{purpose}_id IS NULL;
 SELECT ROW_COUNT();COMMIT;""")
 print(purpose,'added',result)
