package io.ratebraid.core;
public class CheckMask {
    public static void main(String[] args) {
        new CompactingTagIndexTest().everyLiveSubsetOfOnePhysicalBlock();
        System.out.println("Passed everyLiveSubsetOfOnePhysicalBlock (65536 masks)");
    }
}
