# Glance creates widget actions from their class name: keep them and their constructor.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
