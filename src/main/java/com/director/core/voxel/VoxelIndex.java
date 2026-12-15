package com.director.core.voxel;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import com.director.core.voxel.VoxelMorph.Cell;
import com.director.core.voxel.VoxelMorph.Point;

/** Balanced spatial search over unclaimed cells. Preserve original row order on equal distance. */
final class VoxelIndex {
    private record Entry(int index, Point point) {}
    private static final class Node {
        Entry entry;
        Node left, right;
        double x0,y0,z0,x1,y1,z1;
        boolean empty;
        void include(Point p) {
            x0=Math.min(x0,p.x()); y0=Math.min(y0,p.y()); z0=Math.min(z0,p.z());
            x1=Math.max(x1,p.x()); y1=Math.max(y1,p.y()); z1=Math.max(z1,p.z());
        }
        void include(Node child) {
            if (child==null || child.empty) return;
            x0=Math.min(x0,child.x0); y0=Math.min(y0,child.y0); z0=Math.min(z0,child.z0);
            x1=Math.max(x1,child.x1); y1=Math.max(y1,child.y1); z1=Math.max(z1,child.z1);
        }
        void clearBounds() {
            x0=y0=z0=Double.POSITIVE_INFINITY;
            x1=y1=z1=Double.NEGATIVE_INFINITY;
        }
        double distance(Point p) {
            if (empty) return Double.POSITIVE_INFINITY;
            double x=Math.max(0,Math.max(x0-p.x(),p.x()-x1));
            double y=Math.max(0,Math.max(y0-p.y(),p.y()-y1));
            double z=Math.max(0,Math.max(z0-p.z(),p.z()-z1));
            return x*x+y*y+z*z;
        }
        Node parent;
        void remove() {
            entry=null;
            for (Node n=this;n!=null;n=n.parent) {
                n.clearBounds();
                if (n.entry!=null) n.include(n.entry.point);
                n.include(n.left);
                n.include(n.right);
                n.empty=n.x0>n.x1;
            }
        }
    }

    private final Node root;
    private Node best;
    private double distance;
    private int visits;

    VoxelIndex(List<Cell> cells) {
        var entries=new Entry[cells.size()];
        for(int i=0;i<entries.length;i++) entries[i]=new Entry(i,cells.get(i).center());
        root=build(entries,0,entries.length,null);
    }

    private static Node build(Entry[] entries,int lo,int hi,Node parent) {
        if (lo>=hi) return null;
        Node n=new Node();
        n.parent=parent;
        n.clearBounds();
        for (int i=lo;i<hi;i++) n.include(entries[i].point);
        double dx=n.x1-n.x0, dy=n.y1-n.y0, dz=n.z1-n.z0;
        Arrays.sort(entries,lo,hi,Comparator.comparingDouble(e ->
                dx>=dy && dx>=dz ? e.point.x() : dy>=dz ? e.point.y() : e.point.z()));
        int mid=(lo+hi)>>>1;
        n.entry=entries[mid];
        n.left=build(entries,lo,mid,n);
        n.right=build(entries,mid+1,hi,n);
        return n;
    }

    int take(Point p) {
        best=null;
        distance=Double.POSITIVE_INFINITY;
        if (root!=null && !root.empty) search(root,p);
        if (best==null) return -1;
        int index=best.entry.index;
        best.remove();
        return index;
    }

    int visits() { return visits; }

    private void search(Node n,Point p) {
        if (n.entry!=null) {
            visits++;
            double d=n.entry.point.distance(p);
            if (d<distance || d==distance && n.entry.index<best.entry.index) {
                best=n;
                distance=d;
            }
        }
        Node first=n.left, second=n.right;
        if (first==null || first.empty || second!=null && second.distance(p)<first.distance(p)) {
            first=n.right;
            second=n.left;
        }
        if (first!=null && !first.empty && first.distance(p)<=distance) search(first,p);
        if (second!=null && !second.empty && second.distance(p)<=distance) search(second,p);
    }
}
