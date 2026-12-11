# Third-party notices

## KernelSU Floating Bottom Bar

CloudDrop's bottom navigation is adapted from the following KernelSU files:

- `FloatingBottomBar.kt`
- `DampedDragAnimation.kt`
- `InteractiveHighlight.kt`
- `DragGestureInspector.kt`

Upstream project: https://github.com/tiann/KernelSU

Upstream sources:
- https://github.com/tiann/KernelSU/blob/main/manager/app/src/main/java/me/weishu/kernelsu/ui/component/FloatingBottomBar.kt
- https://github.com/tiann/KernelSU/blob/main/manager/app/src/main/java/me/weishu/kernelsu/ui/component/miuix/animation/DampedDragAnimation.kt
- https://github.com/tiann/KernelSU/blob/main/manager/app/src/main/java/me/weishu/kernelsu/ui/component/miuix/animation/InteractiveHighlight.kt
- https://github.com/tiann/KernelSU/blob/main/manager/app/src/main/java/me/weishu/kernelsu/ui/component/miuix/modifier/DragGestureInspector.kt

License: GNU General Public License v3.0 (GPL-3.0). The CloudDrop adaptation keeps KernelSU's pill layout, drag interpolation, press/release springs, rubber-band panel motion, sampled source row, interactive highlight, and refraction dimensions, with API calls adapted to CloudDrop's existing Kyant Backdrop and Material 3 stack.

## Original CloudDrop code

CloudDrop code predating this integration was distributed under the MIT License. The original MIT text is preserved in `LICENSE-MIT`; the integrated application is distributed under GPL-3.0 because it incorporates the KernelSU-derived navigation component.
