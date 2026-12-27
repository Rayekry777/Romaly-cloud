-- Reference data only. Business scenarios are opt-in development fixtures.
INSERT INTO city(code,name,status,sort) VALUES ('610100','西安',1,3);
INSERT INTO district(code,city_code,name,center_longitude,center_latitude,service_radius_km,status,sort) VALUES
('630104','630100','城西区',101.7515,36.6364,18,1,4),
('610103','610100','碑林区',108.9407,34.2448,14,1,1),
('610104','610100','莲湖区',108.9341,34.2654,16,1,2),
('610113','610100','雁塔区',108.9445,34.2143,19,1,3);
