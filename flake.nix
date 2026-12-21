{
  description = "TwoClient (Polyfrost TwoLauncher) pour NixOS";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs {
        inherit system;
        config.allowUnfree = true;
      };

      twoclient = pkgs.callPackage ./nix/package.nix { };
    in
    {
      packages.${system} = {
        inherit twoclient;
        default = twoclient;
      };

      apps.${system}.default = {
        type = "app";
        program = "${twoclient}/bin/twoclient";
      };

      overlays.default = final: prev: {
        twoclient = final.callPackage ./nix/package.nix { };
      };
    };
}
