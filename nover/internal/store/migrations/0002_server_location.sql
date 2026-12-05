-- Where a server is, for the map in the apps. Entered by an administrator;
-- optional (a server without it is listed but not placed on the map).
ALTER TABLE servers
    ADD COLUMN latitude  double precision CHECK (latitude BETWEEN -90 AND 90),
    ADD COLUMN longitude double precision CHECK (longitude BETWEEN -180 AND 180),
    ADD CONSTRAINT servers_location_pair CHECK ((latitude IS NULL) = (longitude IS NULL));
