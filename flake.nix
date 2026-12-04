{
  description = "OpenDC";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = {
    self,
    nixpkgs,
  }: let
    system = "x86_64-linux";

    pkgs = import nixpkgs {
      inherit system;
      config = {
        allowUnfree = true;
      };
    };
  in {
    devShells.${system}.default = pkgs.mkShell {
      buildInputs = with pkgs; [
        jdk21
      ];

      JAVA_HOME = "${pkgs.jdk21}/lib/openjdk";
      pnpm_config_pm_on_fail = "ignore";
    };
  };
}
