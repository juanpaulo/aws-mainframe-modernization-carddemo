       identification division.
       program-id. interest-launcher.
       data division.
       working-storage section.
       01 jcl-parm.
          05 parm-length pic s9(04) comp value 10.
          05 parm-date pic x(10) value '2022071800'.
       procedure division.
           call 'CBACT04C' using by reference jcl-parm
           goback.
