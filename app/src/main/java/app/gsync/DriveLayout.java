package app.gsync;

import java.util.Objects;

final class DriveLayout {
    static final String ROOT_NAME="GSync", PREFERRED_CONTAINER="Folder backups", FALLBACK_CONTAINER="GSync folder pairs";
    static final String ROLE_KEY="gsyncRole", PAIR_KEY="gsyncPair", ROLE_ROOT="root", ROLE_CONTAINER="pair-container";
    private DriveLayout(){}
    static boolean canReuseRoot(String name,String role,String legacyPair){
        return ROLE_ROOT.equals(role) || (ROOT_NAME.equals(name) && legacyPair!=null && legacyPair.matches("[0-9a-f-]{36}"));
    }
    static boolean isContainer(String role){return Objects.equals(ROLE_CONTAINER,role);}
    static String pairLabel(String treeLabel,String id) {
        int i=Math.max(treeLabel.lastIndexOf('/'),treeLabel.lastIndexOf(':'));
        String base=treeLabel.substring(i+1).replaceAll("[\\p{Cntrl}\\\\/]+"," ").trim();
        if(base.isEmpty())base="Android folder";
        int count=base.codePointCount(0,base.length());
        if(count>64)base=base.substring(0,base.offsetByCodePoints(0,64)).trim();
        return base+" ("+id.substring(0,8)+")";
    }
}
