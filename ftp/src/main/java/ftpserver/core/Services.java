package ftpserver.core;

import ftpserver.acl.AclService;
import ftpserver.fs.FileStore;
import ftpserver.rbac.RbacService;
import ftpserver.scan.ScanService;


public record Services(AclService acl, RbacService rbac, ScanService scan, FileStore store, SessionRegistry sessions) {
    public Services(AclService acl, RbacService rbac, ScanService scan, FileStore store) {
        this(acl, rbac, scan, store, null);
    }
}
