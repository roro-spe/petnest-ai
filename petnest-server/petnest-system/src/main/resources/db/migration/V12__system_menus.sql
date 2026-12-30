CREATE TABLE pn_menu (
 section_key VARCHAR(32) PRIMARY KEY,
 title VARCHAR(64) NOT NULL,
 sort_no INT NOT NULL,
 visible BOOLEAN NOT NULL DEFAULT TRUE
);
INSERT INTO pn_menu(section_key,title,sort_no) VALUES
 ('workspace','工作台',0),('booking','预订与房态',10),('owners','主人与宠物',20),
 ('inventory','房间与房位',30),('care','照护与日报',40),('ai','评估与知识库',50),
 ('devices','设备与告警',60),('users','用户管理',70),('roles','角色管理',80),('menus','菜单管理',90);
ALTER TABLE pn_care_media ADD COLUMN object_key VARCHAR(180);

INSERT INTO pn_permission(code,name) VALUES ('staff:system:manage','系统管理');
INSERT INTO pn_role(code,name) VALUES ('system-admin','系统管理员');
INSERT INTO pn_role_permission(role_id,permission_id)
 SELECT r.id,p.id FROM pn_role r,pn_permission p
 WHERE r.code='system-admin' AND p.code='staff:system:manage';
