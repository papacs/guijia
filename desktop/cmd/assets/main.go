// Run from desktop. Regenerate the icon and PE resources without a GUI tool.
package main

import (
	"github.com/tc-hib/winres"
	"image"
	"image/color"
	"math"
	"os"
)

func check(e error) {
	if e != nil {
		panic(e)
	}
}
func main() {
	im := image.NewRGBA(image.Rect(0, 0, 256, 256))
	for j := 0; j < 256; j++ {
		for i := 0; i < 256; i++ {
			x, y := float64(i)/4, float64(j)/4
			if math.Hypot(math.Max(0, math.Abs(x-32)-16), math.Max(0, math.Abs(y-32)-16)) > 16 {
				continue
			}
			green := color.RGBA{17, 102, 90, 255}
			c := green
			if x > 12 && x < 52 && y > 11+math.Abs(x-32)*.85 && y < 52 {
				c = color.RGBA{251, 248, 233, 255}
				if math.Hypot(x-32, y-28) < 6 {
					c = color.RGBA{246, 172, 86, 255}
				}
				if x > 17 && x < 48 && y < 47 && (y > 33+math.Abs(x-25) || y > 36+math.Abs(x-44)*.8) {
					c = green
				}
			}
			im.SetRGBA(i, j, c)
		}
	}
	ic, e := winres.NewIconFromResizedImage(im, []int{256, 64, 48, 32, 24, 16})
	check(e)
	f, e := os.Create("icon.ico")
	check(e)
	check(ic.SaveICO(f))
	check(f.Close())
	var rs winres.ResourceSet
	check(rs.SetIcon(winres.ID(1), ic))
	rs.SetManifest(winres.AppManifest{DPIAwareness: winres.DPIPerMonitorV2})
	f, e = os.Create("app_windows_amd64.syso")
	check(e)
	check(rs.WriteObject(f, winres.ArchAMD64))
	check(f.Close())
}
